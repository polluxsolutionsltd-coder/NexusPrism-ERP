package ke.nexusprism.erp.inventory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.accounting.Money;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Moves stock in and out of warehouses and keeps the on-hand balances, serial numbers and
 * cable reels in step. Each warehouse holds its stock at a moving average cost: stock comes
 * in at its own cost, and goes out at the warehouse's average, or at exactly what is left
 * when the last of it goes.
 */
@Service
public class StockService {

    private final JdbcClient jdbc;

    public StockService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** What the moves of one document have in common. */
    public record Context(UUID entityId, LocalDate date, String kind, UUID goodsReceiptId, UUID stockDocumentId,
            UUID projectId) {
    }

    public record ItemRow(UUID id, String code, String name, String kind, String tracking, String unit,
            UUID businessLineId, boolean isActive) {
    }

    public record SerialInput(String serial, String macAddress, String imei) {
    }

    public record ReelInput(String reelNumber, BigDecimal length) {
    }

    public record Warehouse(UUID id, UUID legalEntityId, String code, String name, boolean isActive) {
    }

    // ------------------------------------------------------------------------------------
    // Lookups
    // ------------------------------------------------------------------------------------

    public ItemRow item(UUID id) {
        return jdbc.sql("SELECT id, code, name, kind, tracking, unit, business_line_id, is_active FROM items WHERE id = :id")
                .param("id", id)
                .query(ItemRow.class)
                .optional()
                .orElseThrow(() -> unprocessable("Item not found"));
    }

    public ItemRow stockItem(UUID id) {
        ItemRow item = item(id);
        if (!item.kind().equals("STOCK")) {
            throw unprocessable(item.code() + " is a service item and is not held in stock");
        }
        return item;
    }

    public Warehouse warehouse(UUID entityId, UUID id) {
        var w = jdbc.sql("SELECT id, legal_entity_id, code, name, is_active FROM warehouses WHERE id = :id")
                .param("id", id)
                .query(Warehouse.class)
                .optional()
                .orElseThrow(() -> unprocessable("Warehouse not found"));
        if (!w.legalEntityId().equals(entityId)) {
            throw unprocessable("Warehouse " + w.code() + " belongs to another company");
        }
        if (!w.isActive()) {
            throw unprocessable("Warehouse " + w.code() + " is closed");
        }
        return w;
    }

    // ------------------------------------------------------------------------------------
    // Quantities and value
    // ------------------------------------------------------------------------------------

    private record Balance(BigDecimal quantity, BigDecimal value) {
    }

    private Balance lock(UUID entityId, UUID warehouseId, UUID itemId) {
        jdbc.sql("""
                INSERT INTO stock_balances (tenant_id, legal_entity_id, warehouse_id, item_id, quantity, value)
                VALUES (:tenant, :entity, :warehouse, :item, 0, 0)
                ON CONFLICT (warehouse_id, item_id) DO NOTHING
                """)
                .param("tenant", TenantContext.require())
                .param("entity", entityId)
                .param("warehouse", warehouseId)
                .param("item", itemId)
                .update();
        return jdbc.sql("SELECT quantity, value FROM stock_balances WHERE warehouse_id = :w AND item_id = :i FOR UPDATE")
                .param("w", warehouseId)
                .param("i", itemId)
                .query(Balance.class)
                .single();
    }

    /** Average cost of one unit in a warehouse; zero when it holds none. */
    public BigDecimal averageCost(UUID warehouseId, UUID itemId) {
        return jdbc.sql("SELECT CASE WHEN quantity > 0 THEN value / quantity ELSE 0 END FROM stock_balances "
                        + "WHERE warehouse_id = :w AND item_id = :i")
                .param("w", warehouseId)
                .param("i", itemId)
                .query(BigDecimal.class)
                .optional()
                .orElse(BigDecimal.ZERO)
                .setScale(4, RoundingMode.HALF_UP);
    }

    /** Puts stock into a warehouse at the given value. */
    public void in(Context c, UUID warehouseId, UUID itemId, BigDecimal quantity, BigDecimal value, UUID serialId,
            UUID reelId) {
        Balance b = lock(c.entityId(), warehouseId, itemId);
        jdbc.sql("UPDATE stock_balances SET quantity = :q, value = :v WHERE warehouse_id = :w AND item_id = :i")
                .param("q", b.quantity().add(quantity))
                .param("v", b.value().add(value))
                .param("w", warehouseId)
                .param("i", itemId)
                .update();
        record(c, warehouseId, itemId, quantity, value, serialId, reelId);
    }

    /** Takes stock out of a warehouse and returns the value it leaves with. */
    public BigDecimal out(Context c, UUID warehouseId, UUID itemId, BigDecimal quantity, UUID serialId, UUID reelId) {
        Balance b = lock(c.entityId(), warehouseId, itemId);
        if (quantity.compareTo(b.quantity()) > 0) {
            ItemRow item = item(itemId);
            throw unprocessable("Only " + b.quantity().stripTrailingZeros().toPlainString() + " " + item.unit() + " of "
                    + item.code() + " is in stock there, not " + quantity.stripTrailingZeros().toPlainString());
        }
        BigDecimal value = quantity.compareTo(b.quantity()) == 0 ? b.value()
                : Money.of(b.value().multiply(quantity).divide(b.quantity(), 6, RoundingMode.HALF_UP));
        jdbc.sql("UPDATE stock_balances SET quantity = :q, value = :v WHERE warehouse_id = :w AND item_id = :i")
                .param("q", b.quantity().subtract(quantity))
                .param("v", b.value().subtract(value))
                .param("w", warehouseId)
                .param("i", itemId)
                .update();
        record(c, warehouseId, itemId, quantity.negate(), value.negate(), serialId, reelId);
        return value;
    }

    private void record(Context c, UUID warehouseId, UUID itemId, BigDecimal quantity, BigDecimal value,
            UUID serialId, UUID reelId) {
        jdbc.sql("""
                INSERT INTO stock_moves (tenant_id, legal_entity_id, move_date, item_id, warehouse_id, quantity, value,
                    kind, goods_receipt_id, stock_document_id, project_id, serial_id, reel_id, created_by)
                VALUES (:tenant, :entity, :date, :item, :warehouse, :quantity, :value, :kind, :receipt, :document,
                    :project, :serial, :reel, :user)
                """)
                .param("tenant", TenantContext.require())
                .param("entity", c.entityId())
                .param("date", c.date())
                .param("item", itemId)
                .param("warehouse", warehouseId)
                .param("quantity", quantity)
                .param("value", value)
                .param("kind", c.kind())
                .param("receipt", c.goodsReceiptId())
                .param("document", c.stockDocumentId())
                .param("project", c.projectId())
                .param("serial", serialId)
                .param("reel", reelId)
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
    }

    // ------------------------------------------------------------------------------------
    // Receiving: quantity, serials or reels, as the item is tracked
    // ------------------------------------------------------------------------------------

    /**
     * Receives a line into a warehouse at its total value, creating the serial numbers or
     * reels it arrives with.
     */
    public void receive(Context c, UUID warehouseId, ItemRow item, BigDecimal quantity, BigDecimal value,
            List<SerialInput> serials, List<ReelInput> reels) {
        switch (item.tracking()) {
            case "SERIAL" -> {
                List<SerialInput> list = serials == null ? List.of() : serials;
                requireWhole(item, quantity);
                if (list.size() != quantity.intValue()) {
                    throw unprocessable(item.code() + ": enter " + quantity.intValue() + " serial numbers, one for "
                            + "each unit (" + list.size() + " given)");
                }
                List<BigDecimal> values = split(value, list.size());
                var seen = new HashSet<String>();
                for (int i = 0; i < list.size(); i++) {
                    SerialInput s = list.get(i);
                    String serial = s.serial() == null ? "" : s.serial().trim();
                    if (serial.isEmpty() || !seen.add(serial.toUpperCase())) {
                        throw unprocessable(item.code() + ": serial numbers must be filled in and different");
                    }
                    UUID serialId = newSerial(c, warehouseId, item, s, serial, values.get(i));
                    in(c, warehouseId, item.id(), BigDecimal.ONE, values.get(i), serialId, null);
                }
            }
            case "REEL" -> {
                List<ReelInput> list = reels == null ? List.of() : reels;
                if (list.isEmpty()) {
                    throw unprocessable(item.code() + ": enter the reels received and the length on each");
                }
                BigDecimal total = list.stream().map(r -> r.length() == null ? BigDecimal.ZERO : r.length())
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                if (total.compareTo(quantity) != 0) {
                    throw unprocessable(item.code() + ": the reels add up to " + total.stripTrailingZeros().toPlainString()
                            + " " + item.unit() + ", not " + quantity.stripTrailingZeros().toPlainString());
                }
                List<BigDecimal> values = splitBy(value, list.stream().map(ReelInput::length).toList());
                for (int i = 0; i < list.size(); i++) {
                    ReelInput r = list.get(i);
                    if (r.length().signum() <= 0 || r.reelNumber() == null || r.reelNumber().isBlank()) {
                        throw unprocessable(item.code() + ": every reel needs a number and a length");
                    }
                    UUID reelId = newReel(c, warehouseId, item, r);
                    in(c, warehouseId, item.id(), r.length(), values.get(i), null, reelId);
                }
            }
            default -> in(c, warehouseId, item.id(), quantity, value, null, null);
        }
    }

    private UUID newSerial(Context c, UUID warehouseId, ItemRow item, SerialInput s, String serial, BigDecimal cost) {
        boolean exists = jdbc.sql("SELECT count(*) > 0 FROM serial_numbers WHERE item_id = :item AND upper(serial) = upper(:serial)")
                .param("item", item.id())
                .param("serial", serial)
                .query(Boolean.class)
                .single();
        if (exists) {
            throw new ApiException(HttpStatus.CONFLICT, item.code() + " serial " + serial + " is already recorded");
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO serial_numbers (id, tenant_id, legal_entity_id, item_id, serial, mac_address, imei,
                    warehouse_id, unit_cost, received_at)
                VALUES (:id, :tenant, :entity, :item, :serial, :mac, :imei, :warehouse, :cost, :date)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", c.entityId())
                .param("item", item.id())
                .param("serial", serial)
                .param("mac", blankToNull(s.macAddress()))
                .param("imei", blankToNull(s.imei()))
                .param("warehouse", warehouseId)
                .param("cost", cost)
                .param("date", c.date())
                .update();
        return id;
    }

    private UUID newReel(Context c, UUID warehouseId, ItemRow item, ReelInput r) {
        String number = r.reelNumber().trim();
        boolean exists = jdbc.sql("SELECT count(*) > 0 FROM cable_reels WHERE item_id = :item AND upper(reel_number) = upper(:n)")
                .param("item", item.id())
                .param("n", number)
                .query(Boolean.class)
                .single();
        if (exists) {
            throw new ApiException(HttpStatus.CONFLICT, item.code() + " reel " + number + " is already recorded");
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO cable_reels (id, tenant_id, legal_entity_id, item_id, reel_number, warehouse_id,
                    initial_length, remaining, received_at)
                VALUES (:id, :tenant, :entity, :item, :number, :warehouse, :length, :length, :date)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", c.entityId())
                .param("item", item.id())
                .param("number", number)
                .param("warehouse", warehouseId)
                .param("length", r.length())
                .param("date", c.date())
                .update();
        return id;
    }

    // ------------------------------------------------------------------------------------
    // Serials and reels on the way out
    // ------------------------------------------------------------------------------------

    public record SerialRow(UUID id, String serial, String status, UUID warehouseId, UUID projectId,
            BigDecimal unitCost) {
    }

    /** Finds and locks the named serials of an item, which must all be in the given state. */
    public List<SerialRow> serials(UUID entityId, ItemRow item, List<String> serials, BigDecimal quantity) {
        List<String> list = serials == null ? List.of() : serials;
        requireWhole(item, quantity);
        if (list.size() != quantity.intValue()) {
            throw unprocessable(item.code() + ": choose " + quantity.intValue() + " serial numbers ("
                    + list.size() + " given)");
        }
        List<SerialRow> rows = new ArrayList<>();
        var seen = new HashSet<UUID>();
        for (String s : list) {
            var row = jdbc.sql("""
                    SELECT id, serial, status, warehouse_id, project_id, unit_cost FROM serial_numbers
                    WHERE item_id = :item AND legal_entity_id = :entity AND upper(serial) = upper(:serial)
                    FOR UPDATE
                    """)
                    .param("item", item.id())
                    .param("entity", entityId)
                    .param("serial", s == null ? "" : s.trim())
                    .query(SerialRow.class)
                    .optional()
                    .orElseThrow(() -> unprocessable(item.code() + " serial " + s + " is not recorded in this company"));
            if (!seen.add(row.id())) {
                throw unprocessable(item.code() + " serial " + s + " is listed twice");
            }
            rows.add(row);
        }
        return rows;
    }

    public void setSerial(UUID id, String status, UUID warehouseId, UUID projectId, LocalDate issuedAt) {
        jdbc.sql("UPDATE serial_numbers SET status = :status, warehouse_id = :w, project_id = :p, issued_at = :d WHERE id = :id")
                .param("id", id)
                .param("status", status)
                .param("w", warehouseId)
                .param("p", projectId)
                .param("d", issuedAt)
                .update();
    }

    public record ReelRow(UUID id, UUID itemId, String reelNumber, UUID warehouseId, BigDecimal remaining) {
    }

    public ReelRow reel(UUID entityId, ItemRow item, UUID reelId) {
        if (reelId == null) {
            throw unprocessable(item.code() + ": choose the reel");
        }
        var reel = jdbc.sql("""
                SELECT id, item_id, reel_number, warehouse_id, remaining FROM cable_reels
                WHERE id = :id AND legal_entity_id = :entity FOR UPDATE
                """)
                .param("id", reelId)
                .param("entity", entityId)
                .query(ReelRow.class)
                .optional()
                .orElseThrow(() -> unprocessable("Reel not found in this company"));
        if (!reel.itemId().equals(item.id())) {
            throw unprocessable("Reel " + reel.reelNumber() + " is not " + item.code());
        }
        return reel;
    }

    public void setReel(UUID id, UUID warehouseId, BigDecimal remaining) {
        jdbc.sql("UPDATE cable_reels SET warehouse_id = :w, remaining = :r WHERE id = :id")
                .param("id", id)
                .param("w", warehouseId)
                .param("r", remaining)
                .update();
    }

    // ------------------------------------------------------------------------------------

    static void requireWhole(ItemRow item, BigDecimal quantity) {
        if (quantity.stripTrailingZeros().scale() > 0) {
            throw unprocessable(item.code() + " is counted by serial number, so its quantity must be whole");
        }
    }

    /** Splits a value into n parts that add up to it exactly. */
    static List<BigDecimal> split(BigDecimal value, int n) {
        List<BigDecimal> parts = new ArrayList<>();
        BigDecimal each = n == 0 ? BigDecimal.ZERO : value.divide(BigDecimal.valueOf(n), 2, RoundingMode.DOWN);
        BigDecimal left = value;
        for (int i = 0; i < n; i++) {
            BigDecimal part = i == n - 1 ? left : each;
            parts.add(part);
            left = left.subtract(part);
        }
        return parts;
    }

    /** Splits a value in proportion to the given weights, adding up to it exactly. */
    static List<BigDecimal> splitBy(BigDecimal value, List<BigDecimal> weights) {
        BigDecimal total = weights.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        List<BigDecimal> parts = new ArrayList<>();
        BigDecimal left = value;
        for (int i = 0; i < weights.size(); i++) {
            BigDecimal part = i == weights.size() - 1 || total.signum() == 0 ? left
                    : Money.of(value.multiply(weights.get(i)).divide(total, 6, RoundingMode.HALF_UP));
            parts.add(part);
            left = left.subtract(part);
        }
        return parts;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
