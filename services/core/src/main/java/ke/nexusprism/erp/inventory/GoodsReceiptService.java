package ke.nexusprism.erp.inventory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.accounting.AccountRepository;
import ke.nexusprism.erp.accounting.LedgerService;
import ke.nexusprism.erp.accounting.LedgerService.DraftLine;
import ke.nexusprism.erp.accounting.Money;
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.inventory.StockService.ItemRow;
import ke.nexusprism.erp.inventory.StockService.ReelInput;
import ke.nexusprism.erp.inventory.StockService.SerialInput;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Goods received notes: stock arriving from a supplier, usually against an approved purchase
 * order. Posting debits inventory and credits "goods received not invoiced" at the order's
 * price (net of VAT, in base currency); the supplier's bill later clears that account.
 */
@Service
public class GoodsReceiptService {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AccountRepository accounts;
    private final SequenceService sequences;
    private final LedgerService ledger;
    private final StockService stock;
    private final AuditService audit;

    public GoodsReceiptService(JdbcClient jdbc, LegalEntityRepository entities, AccountRepository accounts,
            SequenceService sequences, LedgerService ledger, StockService stock, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.accounts = accounts;
        this.sequences = sequences;
        this.ledger = ledger;
        this.stock = stock;
        this.audit = audit;
    }

    public record LineInput(Long purchaseOrderLineId, UUID itemId, BigDecimal quantity, BigDecimal unitCost,
            List<SerialInput> serials, List<ReelInput> reels) {
    }

    public record ReceiptInput(UUID entityId, UUID purchaseOrderId, UUID supplierId, UUID warehouseId,
            LocalDate receiptDate, String deliveryNote, String notes, List<LineInput> lines) {
    }

    /** An order line with what has arrived against it so far. */
    public record OrderLine(long id, int lineNo, String itemCode, String description, BigDecimal ordered,
            BigDecimal received, BigDecimal unitCost, UUID itemId, String itemTracking) {
    }

    /** The lines of a purchase order, with quantities received and the matching stock item. */
    public List<OrderLine> orderLines(UUID purchaseOrderId) {
        return jdbc.sql("""
                SELECT l.id, l.line_no, l.item_code, l.description, l.quantity AS ordered,
                       coalesce((SELECT sum(g.quantity) FROM goods_receipt_lines g
                                 WHERE g.purchase_order_line_id = l.id), 0) AS received,
                       round(l.net_amount / l.quantity * po.exchange_rate, 4) AS unit_cost,
                       i.id AS item_id, i.tracking AS item_tracking
                FROM purchase_order_lines l
                JOIN purchase_orders po ON po.id = l.purchase_order_id
                LEFT JOIN items i ON i.code = upper(trim(l.item_code)) AND i.kind = 'STOCK'
                WHERE l.purchase_order_id = :po
                ORDER BY l.line_no
                """)
                .param("po", purchaseOrderId)
                .query(OrderLine.class)
                .list();
    }

    public UUID receive(ReceiptInput in) {
        entities.require(in.entityId());
        var warehouse = stock.warehouse(in.entityId(), in.warehouseId());
        LocalDate date = in.receiptDate() != null ? in.receiptDate() : LocalDate.now();
        if (in.lines() == null || in.lines().isEmpty()) {
            throw StockService.unprocessable("Enter at least one line received");
        }

        UUID supplierId = in.supplierId();
        Map<Long, OrderLine> orderLines = new LinkedHashMap<>();
        if (in.purchaseOrderId() != null) {
            var po = jdbc.sql("SELECT legal_entity_id, number, supplier_id, status FROM purchase_orders WHERE id = :id FOR UPDATE")
                    .param("id", in.purchaseOrderId())
                    .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2),
                            rs.getObject(3, UUID.class), rs.getString(4)})
                    .optional()
                    .orElseThrow(() -> StockService.unprocessable("Purchase order not found"));
            if (!po[0].equals(in.entityId())) {
                throw StockService.unprocessable("Purchase order " + po[1] + " belongs to another company");
            }
            if (!po[3].equals("APPROVED") && !po[3].equals("CLOSED")) {
                throw StockService.unprocessable("Purchase order " + po[1] + " is " + ((String) po[3]).toLowerCase()
                        + "; only approved orders can be received");
            }
            supplierId = (UUID) po[2];
            orderLines(in.purchaseOrderId()).forEach(l -> orderLines.put(l.id(), l));
        } else if (supplierId == null) {
            throw StockService.unprocessable("Choose the supplier, or the purchase order the goods came on");
        }

        UUID id = UUID.randomUUID();
        String number = sequences.next(in.entityId(), "GRN");
        // The header first, so the stock moves can refer to it; its total is set at the end.
        jdbc.sql("""
                INSERT INTO goods_receipts (id, tenant_id, legal_entity_id, number, supplier_id, purchase_order_id,
                    warehouse_id, receipt_date, delivery_note, notes, total_value, created_by)
                VALUES (:id, :tenant, :entity, :number, :supplier, :po, :warehouse, :date, :dn, :notes, 0, :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", in.entityId())
                .param("number", number)
                .param("supplier", supplierId)
                .param("po", in.purchaseOrderId())
                .param("warehouse", warehouse.id())
                .param("date", date)
                .param("dn", in.deliveryNote())
                .param("notes", in.notes())
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();

        var ctx = new StockService.Context(in.entityId(), date, "RECEIPT", id, null, null);
        BigDecimal total = Money.ZERO;
        Map<UUID, BigDecimal> byBusinessLine = new LinkedHashMap<>();
        int lineNo = 0;
        for (LineInput l : in.lines()) {
            lineNo++;
            if (l.quantity() == null || l.quantity().signum() <= 0) {
                throw StockService.unprocessable("Line " + lineNo + ": enter the quantity received");
            }
            BigDecimal unitCost;
            UUID itemId = l.itemId();
            if (in.purchaseOrderId() != null) {
                OrderLine ol = l.purchaseOrderLineId() == null ? null : orderLines.get(l.purchaseOrderLineId());
                if (ol == null) {
                    throw StockService.unprocessable("Line " + lineNo + ": choose a line of the purchase order");
                }
                if (itemId == null) {
                    itemId = ol.itemId();
                }
                if (itemId == null) {
                    throw StockService.unprocessable("Order line " + ol.lineNo() + " (" + ol.description()
                            + ") has no stock item; choose the item it is");
                }
                BigDecimal open = ol.ordered().subtract(ol.received());
                if (l.quantity().compareTo(open) > 0) {
                    throw StockService.unprocessable("Order line " + ol.lineNo() + ": only "
                            + open.stripTrailingZeros().toPlainString() + " still to receive");
                }
                // Count it now, in case the same order line appears twice on this note.
                orderLines.put(ol.id(), new OrderLine(ol.id(), ol.lineNo(), ol.itemCode(), ol.description(),
                        ol.ordered(), ol.received().add(l.quantity()), ol.unitCost(), ol.itemId(), ol.itemTracking()));
                unitCost = ol.unitCost();
            } else {
                if (itemId == null || l.unitCost() == null || l.unitCost().signum() < 0) {
                    throw StockService.unprocessable("Line " + lineNo + ": choose the item and enter its cost");
                }
                unitCost = l.unitCost().setScale(4, RoundingMode.HALF_UP);
            }
            ItemRow item = stock.stockItem(itemId);
            BigDecimal value = Money.of(l.quantity().multiply(unitCost));
            jdbc.sql("""
                    INSERT INTO goods_receipt_lines (tenant_id, legal_entity_id, goods_receipt_id, line_no,
                        purchase_order_line_id, item_id, quantity, unit_cost, value)
                    VALUES (:tenant, :entity, :receipt, :lineNo, :poLine, :item, :quantity, :cost, :value)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", in.entityId())
                    .param("receipt", id)
                    .param("lineNo", lineNo)
                    .param("poLine", in.purchaseOrderId() != null ? l.purchaseOrderLineId() : null)
                    .param("item", item.id())
                    .param("quantity", l.quantity())
                    .param("cost", unitCost)
                    .param("value", value)
                    .update();
            stock.receive(ctx, warehouse.id(), item, l.quantity(), value, l.serials(), l.reels());
            total = total.add(value);
            byBusinessLine.merge(item.businessLineId() == null ? NONE : item.businessLineId(), value, BigDecimal::add);
        }

        UUID entryId = null;
        if (total.signum() > 0) {
            String supplierName = jdbc.sql("SELECT name FROM suppliers WHERE id = :id").param("id", supplierId)
                    .query(String.class).single();
            String memo = "Goods received " + number + " · " + supplierName;
            List<DraftLine> lines = new ArrayList<>();
            UUID inventory = accounts.requireSystem(in.entityId(), "INVENTORY").id();
            byBusinessLine.forEach((line, value) ->
                    lines.add(DraftLine.debit(inventory, line == NONE ? null : line, memo, value)));
            lines.add(DraftLine.credit(accounts.requireSystem(in.entityId(), "GRNI").id(), null, memo, total));
            entryId = ledger.post(new LedgerService.JournalDraft(in.entityId(), date, memo, "GOODS_RECEIPT", id, null,
                    lines)).id();
        }
        jdbc.sql("UPDATE goods_receipts SET total_value = :total, journal_entry_id = :entry WHERE id = :id")
                .param("total", total)
                .param("entry", entryId)
                .param("id", id)
                .update();
        audit.record(AuthenticatedUser.userId(), "GOODS_RECEIVED", "goods_receipt", id,
                Map.of("number", number, "value", total.toPlainString()));
        return id;
    }

    private static final UUID NONE = new UUID(0, 0);
}
