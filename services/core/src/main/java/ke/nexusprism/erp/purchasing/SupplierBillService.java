package ke.nexusprism.erp.purchasing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.accounting.AccountRepository;
import ke.nexusprism.erp.accounting.LedgerService;
import ke.nexusprism.erp.accounting.LedgerService.DraftLine;
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.documents.BusinessLines;
import ke.nexusprism.erp.countries.CountryPacks;
import ke.nexusprism.erp.documents.DocumentMath;
import ke.nexusprism.erp.documents.DocumentMath.LineInput;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Supplier bills: drafts, posting to the ledger, and the payable balance.
 *
 * <p>Posting debits each line's expense (or asset) account with its business line, debits
 * VAT input, and credits trade payables, or "due to group companies" when the supplier is
 * another company of the group.
 */
@Service
public class SupplierBillService {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AccountRepository accounts;
    private final SequenceService sequences;
    private final LedgerService ledger;
    private final AuditService audit;

    public SupplierBillService(JdbcClient jdbc, LegalEntityRepository entities, AccountRepository accounts,
            SequenceService sequences, LedgerService ledger, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.accounts = accounts;
        this.sequences = sequences;
        this.ledger = ledger;
        this.audit = audit;
    }

    public record BillInput(UUID entityId, UUID supplierId, String supplierInvoiceNumber, LocalDate billDate,
            LocalDate dueDate, String currency, BigDecimal exchangeRate, UUID purchaseOrderId, String notes,
            UUID businessLineId, List<LineInput> lines) {
    }

    public UUID createDraft(BillInput in) {
        return createDraft(in, null, null);
    }

    /**
     * Creates a draft bill. {@code sourceEntityId} and {@code sourceInvoiceId} are set when the
     * bill mirrors another group company's sales invoice.
     */
    public UUID createDraft(BillInput in, UUID sourceEntityId, UUID sourceInvoiceId) {
        var entity = entities.require(in.entityId());
        var supplier = SupplierController.find(jdbc, in.supplierId());
        if (!supplier.isActive()) {
            throw unprocessable("Supplier " + supplier.code() + " is inactive");
        }
        var v = validate(in, entity.baseCurrency(), supplier);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO supplier_bills (id, tenant_id, legal_entity_id, number, supplier_id, supplier_invoice_number,
                    bill_date, due_date, currency, exchange_rate, purchase_order_id, notes, subtotal, tax_total, total,
                    created_by, source_entity_id, source_invoice_id, business_line_id)
                VALUES (:id, :tenant, :entity, :number, :supplier, :supplierNumber, :date, :due, :currency, :rate,
                    :po, :notes, :subtotal, :tax, :total, :user, :sourceEntity, :sourceInvoice, :businessLine)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", in.entityId())
                .param("number", "DRAFT-" + id.toString().substring(0, 8).toUpperCase())
                .param("supplier", supplier.id())
                .param("supplierNumber", in.supplierInvoiceNumber().trim())
                .param("date", v.date())
                .param("due", v.due())
                .param("currency", v.currency())
                .param("rate", v.rate())
                .param("po", in.purchaseOrderId())
                .param("notes", in.notes())
                .param("subtotal", v.totals().subtotal())
                .param("tax", v.totals().taxTotal())
                .param("total", v.totals().total())
                .param("user", AuthenticatedUser.userIdOrNull())
                .param("sourceEntity", sourceEntityId)
                .param("sourceInvoice", sourceInvoiceId)
                .param("businessLine", v.businessLine())
                .update();
        insertLines(id, in.entityId(), v.totals().lines());
        return id;
    }

    public void updateDraft(UUID id, BillInput in) {
        var current = header(id, true);
        requireDraft(current);
        var entity = entities.require(current.legalEntityId());
        var supplier = SupplierController.find(jdbc, in.supplierId());
        var v = validate(new BillInput(current.legalEntityId(), in.supplierId(), in.supplierInvoiceNumber(),
                in.billDate() != null ? in.billDate() : current.billDate(), in.dueDate(), in.currency(),
                in.exchangeRate(), current.purchaseOrderId(), in.notes(), in.businessLineId(), in.lines()),
                entity.baseCurrency(), supplier);
        jdbc.sql("""
                UPDATE supplier_bills SET supplier_id = :supplier, supplier_invoice_number = :supplierNumber,
                       bill_date = :date, due_date = :due, currency = :currency, exchange_rate = :rate, notes = :notes,
                       subtotal = :subtotal, tax_total = :tax, total = :total, business_line_id = :businessLine
                WHERE id = :id
                """)
                .param("id", id)
                .param("businessLine", v.businessLine())
                .param("supplier", supplier.id())
                .param("supplierNumber", in.supplierInvoiceNumber().trim())
                .param("date", v.date())
                .param("due", v.due())
                .param("currency", v.currency())
                .param("rate", v.rate())
                .param("notes", in.notes())
                .param("subtotal", v.totals().subtotal())
                .param("tax", v.totals().taxTotal())
                .param("total", v.totals().total())
                .update();
        jdbc.sql("DELETE FROM supplier_bill_lines WHERE bill_id = :id").param("id", id).update();
        insertLines(id, current.legalEntityId(), v.totals().lines());
    }

    public void cancelDraft(UUID id) {
        var current = header(id, true);
        requireDraft(current);
        jdbc.sql("UPDATE supplier_bills SET status = 'CANCELLED' WHERE id = :id").param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "BILL_CANCELLED", "supplier_bill", id,
                Map.of("supplierInvoice", current.supplierInvoiceNumber()));
    }

    public void post(UUID id) {
        var bill = header(id, true);
        requireDraft(bill);
        var supplier = SupplierController.find(jdbc, bill.supplierId());
        boolean intercompany = supplier.internalEntityId() != null;
        if (intercompany && supplier.internalEntityId().equals(bill.legalEntityId())) {
            throw unprocessable("A company cannot be billed by itself");
        }
        if (bill.sourceInvoiceId() != null) {
            // A bill created from a group company's invoice must still agree with it.
            var source = jdbc.sql("SELECT number, currency, total FROM sales_invoices WHERE id = :id")
                    .param("id", bill.sourceInvoiceId())
                    .query((rs, n) -> new Object[] {rs.getString(1), rs.getString(2), rs.getBigDecimal(3)})
                    .single();
            if (!bill.currency().equals(source[1]) || bill.total().compareTo((BigDecimal) source[2]) != 0) {
                throw unprocessable("This bill no longer matches " + source[0] + " (" + source[1] + " "
                        + ((BigDecimal) source[2]).toPlainString() + "). Change the lines back, or ask the seller "
                        + "for a credit note.");
            }
        }
        UUID payable = accounts.requireSystem(bill.legalEntityId(), intercompany ? "IC_PAYABLE" : "AP").id();
        UUID defaultExpense = accounts.requireSystem(bill.legalEntityId(),
                intercompany ? "IC_EXPENSE" : "GENERAL_EXPENSE").id();
        UUID vatInput = accounts.requireSystem(bill.legalEntityId(), "VAT_INPUT").id();
        String number = sequences.next(bill.legalEntityId(), "BILL");
        String memo = "Bill " + number + " · " + supplier.name() + " " + bill.supplierInvoiceNumber();

        BigDecimal payableBase = DocumentMath.toBase(bill.total(), bill.exchangeRate());
        BigDecimal vatBase = DocumentMath.toBase(bill.taxTotal(), bill.exchangeRate());
        BigDecimal remaining = payableBase.subtract(vatBase);
        List<DraftLine> lines = new ArrayList<>();
        lines.add(DraftLine.credit(payable, null, memo, payableBase));
        List<LineView> billLines = lines(id);
        // Stock items arrive on a goods received note, which credits "goods received not
        // invoiced"; their bill lines clear that account instead of going to an expense.
        var stockCodes = jdbc.sql("SELECT code FROM items WHERE kind = 'STOCK' AND code IN (:codes)")
                .param("codes", billLines.stream().map(l -> l.itemCode() == null ? "" : l.itemCode().trim().toUpperCase())
                        .distinct().toList())
                .query(String.class)
                .set();
        UUID grni = stockCodes.isEmpty() ? null : accounts.requireSystem(bill.legalEntityId(), "GRNI").id();
        for (int i = 0; i < billLines.size(); i++) {
            LineView l = billLines.get(i);
            BigDecimal base = i == billLines.size() - 1 ? remaining : DocumentMath.toBase(l.netAmount(), bill.exchangeRate());
            remaining = remaining.subtract(base);
            boolean stock = l.itemCode() != null && stockCodes.contains(l.itemCode().trim().toUpperCase());
            UUID account = l.expenseAccountId() != null ? l.expenseAccountId() : stock ? grni : defaultExpense;
            lines.add(DraftLine.debit(account, l.businessLineId(), l.description(), base));
        }
        lines.add(DraftLine.debit(vatInput, null, "VAT input", vatBase));

        var entry = ledger.post(new LedgerService.JournalDraft(bill.legalEntityId(), bill.billDate(), memo,
                "SUPPLIER_BILL", id, null, lines));
        jdbc.sql("""
                UPDATE supplier_bills SET number = :number, status = 'POSTED', journal_entry_id = :entry,
                       payable_account_id = :payable, posted_at = now()
                WHERE id = :id
                """)
                .param("number", number)
                .param("entry", entry.id())
                .param("payable", payable)
                .param("id", id)
                .update();
        if (bill.purchaseOrderId() != null) {
            // Close the order once its bills cover its total.
            jdbc.sql("""
                    UPDATE purchase_orders po SET status = 'CLOSED'
                    WHERE po.id = :po AND po.status = 'APPROVED'
                      AND (SELECT coalesce(sum(b.total), 0) FROM supplier_bills b
                           WHERE b.purchase_order_id = po.id AND b.status = 'POSTED') >= po.total
                    """)
                    .param("po", bill.purchaseOrderId())
                    .update();
        }
        audit.record(AuthenticatedUser.userId(), "BILL_POSTED", "supplier_bill", id,
                Map.of("number", number, "total", bill.total().toPlainString(), "currency", bill.currency()));
    }

    // ------------------------------------------------------------------------------------

    public record Header(UUID id, UUID legalEntityId, String number, UUID supplierId, String supplierName,
            String supplierInvoiceNumber, LocalDate billDate, LocalDate dueDate, String currency,
            BigDecimal exchangeRate, String status, UUID purchaseOrderId, String purchaseOrderNumber, String notes,
            BigDecimal subtotal, BigDecimal taxTotal, BigDecimal total, BigDecimal amountPaid, BigDecimal balanceDue,
            UUID payableAccountId, UUID journalEntryId, OffsetDateTime postedAt, OffsetDateTime createdAt,
            UUID sourceEntityId, UUID sourceInvoiceId, String sourceInvoiceNumber, BigDecimal amountCredited,
            UUID businessLineId, String businessLineName, UUID projectId, String projectNumber,
            String projectName) {
    }

    public record LineView(int lineNo, String itemCode, String description, BigDecimal quantity,
            BigDecimal unitPrice, BigDecimal discountPercent, String taxCode, UUID businessLineId,
            UUID expenseAccountId, BigDecimal netAmount, BigDecimal taxAmount) {
    }

    public record Bill(Header header, List<LineView> lines) {
    }

    static final String HEADER_SQL = """
            SELECT b.id, b.legal_entity_id, b.number, b.supplier_id, s.name AS supplier_name, b.supplier_invoice_number,
                   b.bill_date, b.due_date, b.currency, b.exchange_rate, b.status, b.purchase_order_id,
                   po.number AS purchase_order_number, b.notes, b.subtotal, b.tax_total, b.total, b.amount_paid,
                   CASE WHEN b.status = 'POSTED' THEN b.total - b.amount_paid - b.amount_credited ELSE 0 END AS balance_due,
                   b.payable_account_id, b.journal_entry_id, b.posted_at, b.created_at,
                   b.source_entity_id, b.source_invoice_id, si.number AS source_invoice_number, b.amount_credited,
                   b.business_line_id, bl.name AS business_line_name,
                   b.project_id, pj.number AS project_number, pj.name AS project_name
            FROM supplier_bills b
            LEFT JOIN projects pj ON pj.id = b.project_id
            JOIN suppliers s ON s.id = b.supplier_id
            LEFT JOIN purchase_orders po ON po.id = b.purchase_order_id
            LEFT JOIN sales_invoices si ON si.id = b.source_invoice_id
            LEFT JOIN business_lines bl ON bl.id = b.business_line_id
            """;

    public Header header(UUID id, boolean forUpdate) {
        if (forUpdate) {
            jdbc.sql("SELECT 1 FROM supplier_bills WHERE id = :id FOR UPDATE").param("id", id)
                    .query(Integer.class).optional();
        }
        return jdbc.sql(HEADER_SQL + " WHERE b.id = :id")
                .param("id", id)
                .query(Header.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Bill not found"));
    }

    public List<LineView> lines(UUID billId) {
        return jdbc.sql("""
                SELECT line_no, item_code, description, quantity, unit_price, discount_percent, tax_code,
                       business_line_id, expense_account_id, net_amount, tax_amount
                FROM supplier_bill_lines WHERE bill_id = :id ORDER BY line_no
                """)
                .param("id", billId)
                .query(LineView.class)
                .list();
    }

    public Bill get(UUID id) {
        return new Bill(header(id, false), lines(id));
    }

    // ------------------------------------------------------------------------------------

    private record Validated(LocalDate date, LocalDate due, String currency, BigDecimal rate,
            UUID businessLine, DocumentMath.Totals totals) {
    }

    private Validated validate(BillInput in, String baseCurrency, SupplierController.Supplier supplier) {
        if (in.supplierInvoiceNumber() == null || in.supplierInvoiceNumber().isBlank()) {
            throw unprocessable("Enter the supplier's invoice number");
        }
        LocalDate date = in.billDate() != null ? in.billDate() : LocalDate.now();
        String currency = in.currency() == null || in.currency().isBlank() ? supplier.currency() : in.currency().toUpperCase();
        BigDecimal rate = DocumentMath.exchangeRate(currency, baseCurrency, in.exchangeRate());
        LocalDate due = in.dueDate() != null ? in.dueDate() : date.plusDays(supplier.paymentTermsDays());
        if (due.isBefore(date)) {
            throw unprocessable("The due date cannot be before the bill date");
        }
        UUID businessLine = BusinessLines.requireActive(jdbc, in.businessLineId());
        var totals = DocumentMath.calculate(CountryPacks.of(entities.require(in.entityId()).countryCode()), DocumentMath.withBusinessLine(in.lines(), businessLine));
        checkAccounts(accounts, in.entityId(), totals);
        return new Validated(date, due, currency, rate, businessLine, totals);
    }

    /** Purchase lines may go to an expense account, or an asset account for equipment and stock. */
    static void checkAccounts(AccountRepository accounts, UUID entityId, DocumentMath.Totals totals) {
        for (var line : totals.lines()) {
            if (line.accountId() != null) {
                var account = accounts.requireActiveInEntity(line.accountId(), entityId);
                if (!account.type().equals("EXPENSE") && !account.type().equals("ASSET")) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Line " + line.lineNo() + ": account "
                            + account.code() + " is not an expense or asset account");
                }
            }
        }
    }

    private void insertLines(UUID billId, UUID entityId, List<DocumentMath.Line> lines) {
        for (var l : lines) {
            jdbc.sql("""
                    INSERT INTO supplier_bill_lines (tenant_id, legal_entity_id, bill_id, line_no, item_code,
                        description, quantity, unit_price, discount_percent, tax_code, business_line_id,
                        expense_account_id, net_amount, tax_amount)
                    VALUES (:tenant, :entity, :bill, :lineNo, :item, :description, :quantity, :price, :discount,
                        :tax, :businessLine, :account, :net, :vat)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", entityId)
                    .param("bill", billId)
                    .param("lineNo", l.lineNo())
                    .param("item", l.itemCode())
                    .param("description", l.description())
                    .param("quantity", l.quantity())
                    .param("price", l.unitPrice())
                    .param("discount", l.discountPercent())
                    .param("tax", l.taxCode().name())
                    .param("businessLine", l.businessLineId())
                    .param("account", l.accountId())
                    .param("net", l.netAmount())
                    .param("vat", l.taxAmount())
                    .update();
        }
    }

    private static void requireDraft(Header h) {
        if (!h.status().equals("DRAFT")) {
            throw new ApiException(HttpStatus.CONFLICT, "Bill " + h.number() + " is " + h.status().toLowerCase());
        }
    }

    private static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
