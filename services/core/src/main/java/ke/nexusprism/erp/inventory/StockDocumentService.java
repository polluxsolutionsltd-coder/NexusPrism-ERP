package ke.nexusprism.erp.inventory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import ke.nexusprism.erp.projects.ProjectLinks;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Issues (to a project, a customer sale or internal use), returns from projects, transfers
 * between warehouses and stock adjustments. Each is posted as soon as it is saved; a mistake
 * is put right with the opposite document.
 *
 * <p>Journals: an issue debits its cost account (cost of sales unless another is chosen) and
 * credits inventory; a return does the reverse at what the project was charged; a transfer
 * stays within inventory and posts nothing; an adjustment moves inventory against the stock
 * adjustments account, or another chosen account such as retained earnings for opening stock.
 */
@Service
public class StockDocumentService {

    private static final Map<String, String> PREFIX = Map.of(
            "ISSUE", "ISS", "RETURN", "RTN", "TRANSFER", "TRF", "ADJUSTMENT", "ADJ");

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AccountRepository accounts;
    private final SequenceService sequences;
    private final LedgerService ledger;
    private final StockService stock;
    private final AuditService audit;

    public StockDocumentService(JdbcClient jdbc, LegalEntityRepository entities, AccountRepository accounts,
            SequenceService sequences, LedgerService ledger, StockService stock, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.accounts = accounts;
        this.sequences = sequences;
        this.ledger = ledger;
        this.stock = stock;
        this.audit = audit;
    }

    /**
     * One line. {@code quantity} is negative only on adjustments that take stock out.
     * {@code serials} names the units by serial; on stock coming in by adjustment,
     * {@code newSerials} and {@code reels} describe the new units and reels instead.
     */
    public record LineInput(UUID itemId, BigDecimal quantity, BigDecimal unitCost, List<String> serials,
            List<SerialInput> newSerials, UUID reelId, List<ReelInput> reels) {
    }

    public record DocumentInput(UUID entityId, String kind, LocalDate date, UUID warehouseId, UUID toWarehouseId,
            UUID projectId, UUID salesInvoiceId, UUID accountId, String reference, String notes,
            List<LineInput> lines) {
    }

    private record Posted(ItemRow item, BigDecimal value) {
    }

    public UUID post(DocumentInput in) {
        entities.require(in.entityId());
        String kind = in.kind() == null ? "" : in.kind();
        if (!PREFIX.containsKey(kind)) {
            throw StockService.unprocessable("Choose issue, return, transfer or adjustment");
        }
        if (in.lines() == null || in.lines().isEmpty()) {
            throw StockService.unprocessable("Enter at least one line");
        }
        var warehouse = stock.warehouse(in.entityId(), in.warehouseId());
        UUID toWarehouse = null;
        if (kind.equals("TRANSFER")) {
            if (in.toWarehouseId() == null || in.toWarehouseId().equals(in.warehouseId())) {
                throw StockService.unprocessable("Choose a different warehouse to transfer to");
            }
            toWarehouse = stock.warehouse(in.entityId(), in.toWarehouseId()).id();
        }
        UUID projectId = ProjectLinks.requireOpen(jdbc, in.entityId(), in.projectId());
        if (kind.equals("RETURN") && projectId == null) {
            throw StockService.unprocessable("Choose the project the stock is coming back from");
        }
        if (in.salesInvoiceId() != null) {
            boolean ok = jdbc.sql("SELECT count(*) > 0 FROM sales_invoices WHERE id = :id AND legal_entity_id = :entity")
                    .param("id", in.salesInvoiceId()).param("entity", in.entityId()).query(Boolean.class).single();
            if (!ok) {
                throw StockService.unprocessable("Invoice not found in this company");
            }
        }
        UUID contra = contraAccount(in, kind);
        LocalDate date = in.date() != null ? in.date() : LocalDate.now();

        UUID id = UUID.randomUUID();
        String number = sequences.next(in.entityId(), PREFIX.get(kind));
        jdbc.sql("""
                INSERT INTO stock_documents (id, tenant_id, legal_entity_id, number, kind, doc_date, warehouse_id,
                    to_warehouse_id, project_id, sales_invoice_id, account_id, reference, notes, total_value, created_by)
                VALUES (:id, :tenant, :entity, :number, :kind, :date, :warehouse, :to, :project, :invoice, :account,
                    :reference, :notes, 0, :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", in.entityId())
                .param("number", number)
                .param("kind", kind)
                .param("date", date)
                .param("warehouse", warehouse.id())
                .param("to", toWarehouse)
                .param("project", projectId)
                .param("invoice", in.salesInvoiceId())
                .param("account", contra)
                .param("reference", in.reference())
                .param("notes", in.notes())
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();

        var ctx = new StockService.Context(in.entityId(), date, kind, null, id, projectId);
        List<Posted> posted = new ArrayList<>();
        int lineNo = 0;
        for (LineInput l : in.lines()) {
            lineNo++;
            if (l.quantity() == null || l.quantity().signum() == 0
                    || (!kind.equals("ADJUSTMENT") && l.quantity().signum() < 0)) {
                throw StockService.unprocessable("Line " + lineNo + ": enter a quantity");
            }
            if (l.itemId() == null) {
                throw StockService.unprocessable("Line " + lineNo + ": choose the item");
            }
            ItemRow item = stock.stockItem(l.itemId());
            BigDecimal value = switch (kind) {
                case "ISSUE" -> issue(ctx, warehouse.id(), item, l, projectId, date);
                case "RETURN" -> giveBack(ctx, warehouse.id(), item, l, projectId);
                case "TRANSFER" -> transfer(ctx, warehouse.id(), toWarehouse, item, l);
                default -> adjust(ctx, warehouse.id(), item, l);
            };
            BigDecimal quantity = l.quantity();
            jdbc.sql("""
                    INSERT INTO stock_document_lines (tenant_id, legal_entity_id, stock_document_id, line_no, item_id,
                        quantity, unit_cost, value, reel_id)
                    VALUES (:tenant, :entity, :doc, :lineNo, :item, :quantity, :cost, :value, :reel)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", in.entityId())
                    .param("doc", id)
                    .param("lineNo", lineNo)
                    .param("item", item.id())
                    .param("quantity", quantity)
                    .param("cost", value.abs().divide(quantity.abs(), 4, RoundingMode.HALF_UP))
                    .param("value", value)
                    .param("reel", l.reelId())
                    .update();
            posted.add(new Posted(item, value));
        }

        BigDecimal total = posted.stream().map(Posted::value).reduce(Money.ZERO, BigDecimal::add);
        UUID entryId = kind.equals("TRANSFER") ? null : journal(in.entityId(), kind, number, date, projectId, contra,
                id, posted, in.reference());
        jdbc.sql("UPDATE stock_documents SET total_value = :total, journal_entry_id = :entry WHERE id = :id")
                .param("total", total)
                .param("entry", entryId)
                .param("id", id)
                .update();
        audit.record(AuthenticatedUser.userId(), "STOCK_" + kind, "stock_document", id,
                Map.of("number", number, "value", total.toPlainString()));
        return id;
    }

    // ------------------------------------------------------------------------------------
    // Each kind of line
    // ------------------------------------------------------------------------------------

    private BigDecimal issue(StockService.Context c, UUID warehouseId, ItemRow item, LineInput l, UUID projectId,
            LocalDate date) {
        switch (item.tracking()) {
            case "SERIAL" -> {
                BigDecimal total = Money.ZERO;
                for (var s : stock.serials(c.entityId(), item, l.serials(), l.quantity())) {
                    requireInStock(item, s, warehouseId);
                    total = total.add(stock.out(c, warehouseId, item.id(), BigDecimal.ONE, s.id(), null));
                    stock.setSerial(s.id(), "ISSUED", null, projectId, date);
                }
                return total;
            }
            case "REEL" -> {
                var reel = stock.reel(c.entityId(), item, l.reelId());
                if (!Objects.equals(reel.warehouseId(), warehouseId)) {
                    throw StockService.unprocessable("Reel " + reel.reelNumber() + " is in another warehouse");
                }
                if (l.quantity().compareTo(reel.remaining()) > 0) {
                    throw StockService.unprocessable("Reel " + reel.reelNumber() + " has only "
                            + reel.remaining().stripTrailingZeros().toPlainString() + " " + item.unit() + " left");
                }
                BigDecimal value = stock.out(c, warehouseId, item.id(), l.quantity(), null, reel.id());
                stock.setReel(reel.id(), warehouseId, reel.remaining().subtract(l.quantity()));
                return value;
            }
            default -> {
                return stock.out(c, warehouseId, item.id(), l.quantity(), null, null);
            }
        }
    }

    /** Stock back from a project comes in at what the project was charged for it. */
    private BigDecimal giveBack(StockService.Context c, UUID warehouseId, ItemRow item, LineInput l, UUID projectId) {
        var net = jdbc.sql("""
                SELECT coalesce(-sum(quantity), 0) AS quantity, coalesce(-sum(value), 0) AS value FROM stock_moves
                WHERE project_id = :project AND item_id = :item AND kind IN ('ISSUE', 'RETURN')
                """)
                .param("project", projectId)
                .param("item", item.id())
                .query((rs, n) -> new BigDecimal[] {rs.getBigDecimal(1), rs.getBigDecimal(2)})
                .single();
        if (l.quantity().compareTo(net[0]) > 0) {
            throw StockService.unprocessable("Only " + net[0].stripTrailingZeros().toPlainString() + " " + item.unit()
                    + " of " + item.code() + " is out on this project");
        }
        BigDecimal value = l.quantity().compareTo(net[0]) == 0 ? net[1]
                : Money.of(net[1].multiply(l.quantity()).divide(net[0], 6, RoundingMode.HALF_UP));
        switch (item.tracking()) {
            case "SERIAL" -> {
                var serials = stock.serials(c.entityId(), item, l.serials(), l.quantity());
                List<BigDecimal> values = StockService.split(value, serials.size());
                for (int i = 0; i < serials.size(); i++) {
                    var s = serials.get(i);
                    if (!s.status().equals("ISSUED") || !Objects.equals(s.projectId(), projectId)) {
                        throw StockService.unprocessable(item.code() + " serial " + s.serial()
                                + " was not issued to this project");
                    }
                    stock.in(c, warehouseId, item.id(), BigDecimal.ONE, values.get(i), s.id(), null);
                    stock.setSerial(s.id(), "IN_STOCK", warehouseId, null, null);
                }
            }
            case "REEL" -> {
                var reel = stock.reel(c.entityId(), item, l.reelId());
                stock.in(c, warehouseId, item.id(), l.quantity(), value, null, reel.id());
                if (reel.remaining().signum() > 0 && !Objects.equals(reel.warehouseId(), warehouseId)) {
                    throw StockService.unprocessable("Reel " + reel.reelNumber() + " still has cable in another "
                            + "warehouse; return it there, or transfer it first");
                }
                stock.setReel(reel.id(), warehouseId, reel.remaining().add(l.quantity()));
            }
            default -> stock.in(c, warehouseId, item.id(), l.quantity(), value, null, null);
        }
        return value;
    }

    private BigDecimal transfer(StockService.Context c, UUID from, UUID to, ItemRow item, LineInput l) {
        switch (item.tracking()) {
            case "SERIAL" -> {
                BigDecimal total = Money.ZERO;
                for (var s : stock.serials(c.entityId(), item, l.serials(), l.quantity())) {
                    requireInStock(item, s, from);
                    BigDecimal v = stock.out(c, from, item.id(), BigDecimal.ONE, s.id(), null);
                    stock.in(c, to, item.id(), BigDecimal.ONE, v, s.id(), null);
                    stock.setSerial(s.id(), "IN_STOCK", to, null, null);
                    total = total.add(v);
                }
                return total;
            }
            case "REEL" -> {
                var reel = stock.reel(c.entityId(), item, l.reelId());
                if (!Objects.equals(reel.warehouseId(), from) || reel.remaining().signum() == 0) {
                    throw StockService.unprocessable("Reel " + reel.reelNumber() + " is not in that warehouse");
                }
                if (l.quantity().compareTo(reel.remaining()) != 0) {
                    throw StockService.unprocessable("Reel " + reel.reelNumber() + " moves whole: "
                            + reel.remaining().stripTrailingZeros().toPlainString() + " " + item.unit());
                }
                BigDecimal v = stock.out(c, from, item.id(), l.quantity(), null, reel.id());
                stock.in(c, to, item.id(), l.quantity(), v, null, reel.id());
                stock.setReel(reel.id(), to, reel.remaining());
                return v;
            }
            default -> {
                BigDecimal v = stock.out(c, from, item.id(), l.quantity(), null, null);
                stock.in(c, to, item.id(), l.quantity(), v, null, null);
                return v;
            }
        }
    }

    /** Positive adjustments come in at the cost given (or the warehouse's average); negative go out at average. */
    private BigDecimal adjust(StockService.Context c, UUID warehouseId, ItemRow item, LineInput l) {
        if (l.quantity().signum() > 0) {
            BigDecimal unitCost = l.unitCost() != null ? l.unitCost() : stock.averageCost(warehouseId, item.id());
            if (unitCost.signum() < 0) {
                throw StockService.unprocessable(item.code() + ": the cost cannot be negative");
            }
            BigDecimal value = Money.of(l.quantity().multiply(unitCost));
            stock.receive(c, warehouseId, item, l.quantity(), value, l.newSerials(), l.reels());
            return value;
        }
        BigDecimal quantity = l.quantity().negate();
        switch (item.tracking()) {
            case "SERIAL" -> {
                BigDecimal total = Money.ZERO;
                for (var s : stock.serials(c.entityId(), item, l.serials(), quantity)) {
                    requireInStock(item, s, warehouseId);
                    total = total.add(stock.out(c, warehouseId, item.id(), BigDecimal.ONE, s.id(), null));
                    stock.setSerial(s.id(), "WRITTEN_OFF", null, null, c.date());
                }
                return total.negate();
            }
            case "REEL" -> {
                var reel = stock.reel(c.entityId(), item, l.reelId());
                if (!Objects.equals(reel.warehouseId(), warehouseId) || quantity.compareTo(reel.remaining()) > 0) {
                    throw StockService.unprocessable("Reel " + reel.reelNumber() + " has only "
                            + reel.remaining().stripTrailingZeros().toPlainString() + " " + item.unit() + " there");
                }
                BigDecimal v = stock.out(c, warehouseId, item.id(), quantity, null, reel.id());
                stock.setReel(reel.id(), warehouseId, reel.remaining().subtract(quantity));
                return v.negate();
            }
            default -> {
                return stock.out(c, warehouseId, item.id(), quantity, null, null).negate();
            }
        }
    }

    private static void requireInStock(ItemRow item, StockService.SerialRow s, UUID warehouseId) {
        if (!s.status().equals("IN_STOCK") || !Objects.equals(s.warehouseId(), warehouseId)) {
            throw StockService.unprocessable(item.code() + " serial " + s.serial() + " is not in stock in that warehouse");
        }
    }

    // ------------------------------------------------------------------------------------
    // Journal
    // ------------------------------------------------------------------------------------

    private UUID contraAccount(DocumentInput in, String kind) {
        if (kind.equals("TRANSFER")) {
            return null;
        }
        if (in.accountId() == null) {
            return accounts.requireSystem(in.entityId(),
                    kind.equals("ADJUSTMENT") ? "STOCK_ADJUSTMENT" : "COST_OF_SALES").id();
        }
        var account = accounts.requireActiveInEntity(in.accountId(), in.entityId());
        if ("INVENTORY".equals(account.systemKey())) {
            throw StockService.unprocessable("Choose an account other than inventory itself");
        }
        if (!kind.equals("ADJUSTMENT") && !account.type().equals("EXPENSE") && !account.type().equals("ASSET")) {
            throw StockService.unprocessable("Account " + account.code() + " is not an expense or asset account");
        }
        return account.id();
    }

    private UUID journal(UUID entityId, String kind, String number, LocalDate date, UUID projectId, UUID contra,
            UUID documentId, List<Posted> posted, String reference) {
        UUID projectLine = projectId == null ? null : jdbc.sql("SELECT business_line_id FROM projects WHERE id = :id")
                .param("id", projectId)
                .query((rs, n) -> rs.getObject(1, UUID.class))
                .list().getFirst();
        // Value into inventory (positive) or out of it (negative), per business line.
        Map<UUID, BigDecimal> byLine = new LinkedHashMap<>();
        for (Posted p : posted) {
            BigDecimal intoInventory = kind.equals("ISSUE") ? p.value().negate() : p.value();
            UUID line = projectLine != null ? projectLine : p.item().businessLineId();
            byLine.merge(line == null ? NONE : line, intoInventory, BigDecimal::add);
        }
        UUID inventory = accounts.requireSystem(entityId, "INVENTORY").id();
        String label = switch (kind) {
            case "ISSUE" -> "Stock issue ";
            case "RETURN" -> "Stock return ";
            default -> "Stock adjustment ";
        };
        String memo = label + number + (reference == null || reference.isBlank() ? "" : " · " + reference);
        List<DraftLine> lines = new ArrayList<>();
        byLine.forEach((line, amount) -> {
            UUID bl = line == NONE ? null : line;
            if (amount.signum() > 0) {
                lines.add(DraftLine.debit(inventory, bl, memo, amount));
                lines.add(DraftLine.credit(contra, bl, memo, amount));
            } else if (amount.signum() < 0) {
                lines.add(DraftLine.credit(inventory, bl, memo, amount.negate()));
                lines.add(DraftLine.debit(contra, bl, memo, amount.negate()));
            }
        });
        if (lines.isEmpty()) {
            return null; // nothing of value moved, e.g. free items
        }
        return ledger.post(new LedgerService.JournalDraft(entityId, date, memo, "STOCK_" + kind, documentId, null,
                lines)).id();
    }

    private static final UUID NONE = new UUID(0, 0);
}
