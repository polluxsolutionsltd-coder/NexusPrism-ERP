package ke.nexusprism.erp.sales;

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
import ke.nexusprism.erp.accounting.Money;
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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Sales invoices and credit notes: drafts, posting to the ledger, and settlement.
 *
 * <p>Posting an invoice debits receivables (or "due from group companies" for a customer
 * that is another company of the group), credits income per line and credits VAT output.
 * A credit note does the reverse and reduces the balance of the invoice it credits.
 */
@Service
public class SalesInvoiceService {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AccountRepository accounts;
    private final SequenceService sequences;
    private final LedgerService ledger;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final ke.nexusprism.erp.revenue.RevenueService revenue;

    public SalesInvoiceService(JdbcClient jdbc, LegalEntityRepository entities, AccountRepository accounts,
            SequenceService sequences, LedgerService ledger, AuditService audit, ApplicationEventPublisher events,
            ke.nexusprism.erp.revenue.RevenueService revenue) {
        this.revenue = revenue;
        this.jdbc = jdbc;
        this.entities = entities;
        this.accounts = accounts;
        this.sequences = sequences;
        this.ledger = ledger;
        this.audit = audit;
        this.events = events;
    }

    /** Published inside the posting transaction, so listeners can add work to it. */
    public record InvoicePosted(UUID invoiceId, UUID entityId, String kind) {
    }

    public record InvoiceInput(UUID entityId, UUID customerId, LocalDate invoiceDate, LocalDate dueDate,
            String currency, BigDecimal exchangeRate, String reference, String notes, UUID businessLineId,
            List<LineInput> lines) {
    }

    // ------------------------------------------------------------------------------------
    // Drafts
    // ------------------------------------------------------------------------------------

    public UUID createDraft(InvoiceInput in) {
        return createDraft(in, "INVOICE", null, null);
    }

    UUID createDraft(InvoiceInput in, String kind, UUID originalInvoiceId, UUID quotationId) {
        var entity = entities.require(in.entityId());
        var customer = CustomerController.find(jdbc, in.customerId());
        if (!customer.isActive()) {
            throw unprocessable("Customer " + customer.code() + " is inactive");
        }
        LocalDate date = in.invoiceDate() != null ? in.invoiceDate() : LocalDate.now();
        String currency = blank(in.currency()) ? customer.currency() : in.currency().toUpperCase();
        BigDecimal rate = DocumentMath.exchangeRate(currency, entity.baseCurrency(), in.exchangeRate());
        UUID businessLine = BusinessLines.requireActive(jdbc, in.businessLineId());
        var totals = calculate(in.entityId(), DocumentMath.withBusinessLine(in.lines(), businessLine));
        LocalDate due = in.dueDate() != null ? in.dueDate() : date.plusDays(customer.paymentTermsDays());
        if (due.isBefore(date)) {
            throw unprocessable("The due date cannot be before the invoice date");
        }

        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO sales_invoices (id, tenant_id, legal_entity_id, number, kind, customer_id, invoice_date,
                    due_date, currency, exchange_rate, quotation_id, original_invoice_id, reference, notes,
                    subtotal, tax_total, total, created_by, business_line_id)
                VALUES (:id, :tenant, :entity, :number, :kind, :customer, :date, :due, :currency, :rate, :quotation,
                    :original, :reference, :notes, :subtotal, :tax, :total, :user, :businessLine)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", in.entityId())
                .param("number", "DRAFT-" + id.toString().substring(0, 8).toUpperCase())
                .param("kind", kind)
                .param("customer", customer.id())
                .param("date", date)
                .param("due", due)
                .param("currency", currency)
                .param("rate", rate)
                .param("quotation", quotationId)
                .param("original", originalInvoiceId)
                .param("reference", in.reference())
                .param("notes", in.notes())
                .param("subtotal", totals.subtotal())
                .param("tax", totals.taxTotal())
                .param("total", totals.total())
                .param("user", AuthenticatedUser.userIdOrNull())
                .param("businessLine", businessLine)
                .update();
        insertLines(id, in.entityId(), totals.lines());
        return id;
    }

    public void updateDraft(UUID id, InvoiceInput in) {
        var current = header(id, true);
        requireDraft(current);
        if (!current.kind().equals("INVOICE")) {
            throw unprocessable("Credit notes are posted when created and cannot be edited");
        }
        var entity = entities.require(current.legalEntityId());
        var customer = CustomerController.find(jdbc, in.customerId());
        LocalDate date = in.invoiceDate() != null ? in.invoiceDate() : current.invoiceDate();
        String currency = blank(in.currency()) ? customer.currency() : in.currency().toUpperCase();
        BigDecimal rate = DocumentMath.exchangeRate(currency, entity.baseCurrency(), in.exchangeRate());
        UUID businessLine = BusinessLines.requireActive(jdbc, in.businessLineId());
        var totals = calculate(current.legalEntityId(), DocumentMath.withBusinessLine(in.lines(), businessLine));
        LocalDate due = in.dueDate() != null ? in.dueDate() : date.plusDays(customer.paymentTermsDays());
        if (due.isBefore(date)) {
            throw unprocessable("The due date cannot be before the invoice date");
        }
        jdbc.sql("""
                UPDATE sales_invoices SET customer_id = :customer, invoice_date = :date, due_date = :due,
                       currency = :currency, exchange_rate = :rate, reference = :reference, notes = :notes,
                       subtotal = :subtotal, tax_total = :tax, total = :total, business_line_id = :businessLine
                WHERE id = :id
                """)
                .param("id", id)
                .param("businessLine", businessLine)
                .param("customer", customer.id())
                .param("date", date)
                .param("due", due)
                .param("currency", currency)
                .param("rate", rate)
                .param("reference", in.reference())
                .param("notes", in.notes())
                .param("subtotal", totals.subtotal())
                .param("tax", totals.taxTotal())
                .param("total", totals.total())
                .update();
        jdbc.sql("DELETE FROM sales_invoice_lines WHERE invoice_id = :id").param("id", id).update();
        insertLines(id, current.legalEntityId(), totals.lines());
    }

    public void cancelDraft(UUID id) {
        var current = header(id, true);
        requireDraft(current);
        jdbc.sql("UPDATE sales_invoices SET status = 'CANCELLED' WHERE id = :id").param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "INVOICE_CANCELLED", "sales_invoice", id,
                Map.of("number", current.number()));
    }

    // ------------------------------------------------------------------------------------
    // Posting
    // ------------------------------------------------------------------------------------

    public void post(UUID id) {
        var inv = header(id, true);
        requireDraft(inv);
        var customer = CustomerController.find(jdbc, inv.customerId());
        boolean creditNote = inv.kind().equals("CREDIT_NOTE");
        boolean intercompany = customer.internalEntityId() != null;
        if (intercompany && customer.internalEntityId().equals(inv.legalEntityId())) {
            throw unprocessable("A company cannot invoice itself");
        }

        UUID receivable;
        BigDecimal receivableAmount;
        if (creditNote) {
            var original = header(inv.originalInvoiceId(), true);
            BigDecimal outstanding = original.total().subtract(original.amountPaid()).subtract(original.amountCredited());
            if (inv.total().compareTo(outstanding) > 0) {
                throw unprocessable("The credit note (" + inv.total() + ") is more than the balance still due on "
                        + original.number() + " (" + outstanding + ")");
            }
            receivable = original.receivableAccountId();
            BigDecimal before = original.amountPaid().add(original.amountCredited());
            receivableAmount = DocumentMath.settlementInBase(before, inv.total(), original.exchangeRate());
            jdbc.sql("UPDATE sales_invoices SET amount_credited = amount_credited + :amount WHERE id = :id")
                    .param("amount", inv.total())
                    .param("id", original.id())
                    .update();
        } else {
            receivable = accounts.requireSystem(inv.legalEntityId(), intercompany ? "IC_RECEIVABLE" : "AR").id();
            receivableAmount = DocumentMath.toBase(inv.total(), inv.exchangeRate());
        }

        String number = sequences.next(inv.legalEntityId(), creditNote ? "CRN" : "INV");
        UUID defaultIncome = accounts.requireSystem(inv.legalEntityId(), intercompany ? "IC_REVENUE" : "SALES").id();
        // IFRS 15: income for a service period, or for a revenue arrangement, waits in deferred
        // revenue until it is recognised.
        UUID arrangement = arrangementOf(id);
        UUID deferred = null;
        if (arrangement != null || lines(id).stream().anyMatch(l -> l.serviceFrom() != null)) {
            if (intercompany) {
                throw unprocessable("Service periods and revenue arrangements are not used on invoices to group companies");
            }
            deferred = revenue.deferredAccount(inv.legalEntityId());
        }
        List<BigDecimal> bases = new ArrayList<>();

        // Income per line and VAT in base currency; the last income line absorbs rounding so
        // the entry balances against the receivable.
        List<DraftLine> incomeLines = new ArrayList<>();
        BigDecimal vatBase = DocumentMath.toBase(inv.taxTotal(), inv.exchangeRate());
        BigDecimal remaining = receivableAmount.subtract(vatBase);
        List<LineView> lines = lines(id);
        for (int i = 0; i < lines.size(); i++) {
            LineView l = lines.get(i);
            BigDecimal base = i == lines.size() - 1 ? remaining : DocumentMath.toBase(l.netAmount(), inv.exchangeRate());
            remaining = remaining.subtract(base);
            bases.add(base);
            UUID account = l.incomeAccountId() != null ? l.incomeAccountId() : defaultIncome;
            if (arrangement != null || l.serviceFrom() != null) {
                account = deferred;
            }
            incomeLines.add(creditNote
                    ? DraftLine.debit(account, l.businessLineId(), l.description(), base)
                    : DraftLine.credit(account, l.businessLineId(), l.description(), base));
        }
        UUID vatAccount = accounts.requireSystem(inv.legalEntityId(), "VAT_OUTPUT").id();
        List<DraftLine> all = new ArrayList<>();
        String memo = (creditNote ? "Credit note " : "Invoice ") + number + " · " + customer.name();
        all.add(creditNote ? DraftLine.credit(receivable, null, memo, receivableAmount)
                : DraftLine.debit(receivable, null, memo, receivableAmount));
        all.addAll(incomeLines);
        all.add(creditNote ? DraftLine.debit(vatAccount, null, "VAT output", vatBase)
                : DraftLine.credit(vatAccount, null, "VAT output", vatBase));
        if (incomeLines.stream().anyMatch(l -> l.debit().signum() < 0 || l.credit().signum() < 0)) {
            throw unprocessable("The invoice amounts do not convert cleanly to base currency");
        }

        var entry = ledger.post(new LedgerService.JournalDraft(inv.legalEntityId(), inv.invoiceDate(), memo,
                creditNote ? "CREDIT_NOTE" : "SALES_INVOICE", id, null, all));
        if (arrangement == null) {
            for (int i = 0; i < lines.size(); i++) {
                LineView l = lines.get(i);
                if (l.serviceFrom() != null) {
                    BigDecimal amount = creditNote ? bases.get(i).negate() : bases.get(i);
                    revenue.schedule(inv.legalEntityId(), inv.customerId(), id, l.lineNo(), null,
                            number + " · " + l.description(),
                            l.incomeAccountId() != null ? l.incomeAccountId() : defaultIncome, l.businessLineId(),
                            amount, l.serviceFrom(), l.serviceTo());
                }
            }
        }
        jdbc.sql("""
                UPDATE sales_invoices SET number = :number, status = 'POSTED', journal_entry_id = :entry,
                       receivable_account_id = :receivable, posted_at = now(),
                       amount_credited = CASE WHEN kind = 'CREDIT_NOTE' THEN total ELSE 0 END
                WHERE id = :id
                """)
                .param("number", number)
                .param("entry", entry.id())
                .param("receivable", receivable)
                .param("id", id)
                .update();
        if (inv.quotationId() != null) {
            jdbc.sql("UPDATE quotations SET status = 'INVOICED' WHERE id = :id").param("id", inv.quotationId()).update();
        }
        audit.record(AuthenticatedUser.userId(), creditNote ? "CREDIT_NOTE_POSTED" : "INVOICE_POSTED", "sales_invoice",
                id, Map.of("number", number, "total", inv.total().toPlainString(), "currency", inv.currency()));
        events.publishEvent(new InvoicePosted(id, inv.legalEntityId(), inv.kind()));
    }

    /** Creates and posts a credit note against a posted invoice. Without lines, credits it in full. */
    public UUID creditNote(UUID invoiceId, LocalDate date, String reason, List<LineInput> lines) {
        var original = header(invoiceId, true);
        if (!original.status().equals("POSTED") || !original.kind().equals("INVOICE")) {
            throw unprocessable("Only posted invoices can be credited");
        }
        List<LineInput> creditLines = lines != null && !lines.isEmpty() ? lines
                : lines(invoiceId).stream().map(l -> new LineInput(l.itemCode(), l.description(), l.quantity(),
                        l.unitPrice(), l.discountPercent(), l.taxCode(), l.businessLineId(), l.incomeAccountId(),
                        l.serviceFrom(), l.serviceTo()))
                        .toList();
        LocalDate creditDate = date != null ? date : LocalDate.now();
        UUID id = createDraft(new InvoiceInput(original.legalEntityId(), original.customerId(), creditDate, creditDate,
                original.currency(), original.exchangeRate(), "Credit for " + original.number(), reason,
                original.businessLineId(), creditLines),
                "CREDIT_NOTE", invoiceId, null);
        jdbc.sql("UPDATE sales_invoices SET revenue_arrangement_id = :a WHERE id = :id")
                .param("a", arrangementOf(invoiceId)).param("id", id).update();
        post(id);
        return id;
    }

    // ------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------

    public record Header(UUID id, UUID legalEntityId, String number, String kind, UUID customerId,
            String customerName, LocalDate invoiceDate, LocalDate dueDate, String currency, BigDecimal exchangeRate,
            String status, UUID quotationId, UUID originalInvoiceId, String reference, String notes,
            BigDecimal subtotal, BigDecimal taxTotal, BigDecimal total, BigDecimal amountPaid,
            BigDecimal amountCredited, BigDecimal balanceDue, UUID receivableAccountId, UUID journalEntryId,
            OffsetDateTime postedAt, OffsetDateTime createdAt, UUID businessLineId, String businessLineName,
            UUID projectId, String projectNumber, String projectName, UUID revenueArrangementId,
            String revenueArrangementNumber) {
    }

    public record LineView(int lineNo, String itemCode, String description, BigDecimal quantity,
            BigDecimal unitPrice, BigDecimal discountPercent, String taxCode, UUID businessLineId,
            UUID incomeAccountId, BigDecimal netAmount, BigDecimal taxAmount, LocalDate serviceFrom,
            LocalDate serviceTo) {
    }

    public record Invoice(Header header, List<LineView> lines) {
    }

    static final String HEADER_SQL = """
            SELECT i.id, i.legal_entity_id, i.number, i.kind, i.customer_id, c.name AS customer_name, i.invoice_date,
                   i.due_date, i.currency, i.exchange_rate, i.status, i.quotation_id, i.original_invoice_id,
                   i.reference, i.notes, i.subtotal, i.tax_total, i.total, i.amount_paid, i.amount_credited,
                   CASE WHEN i.kind = 'INVOICE' AND i.status = 'POSTED'
                        THEN i.total - i.amount_paid - i.amount_credited ELSE 0 END AS balance_due,
                   i.receivable_account_id, i.journal_entry_id, i.posted_at, i.created_at,
                   i.business_line_id, bl.name AS business_line_name,
                   i.project_id, pj.number AS project_number, pj.name AS project_name,
                   i.revenue_arrangement_id, ra.number AS revenue_arrangement_number
            FROM sales_invoices i JOIN customers c ON c.id = i.customer_id
            LEFT JOIN revenue_arrangements ra ON ra.id = i.revenue_arrangement_id
            LEFT JOIN business_lines bl ON bl.id = i.business_line_id
            LEFT JOIN projects pj ON pj.id = i.project_id
            """;

    public Header header(UUID id, boolean forUpdate) {
        if (forUpdate) {
            jdbc.sql("SELECT 1 FROM sales_invoices WHERE id = :id FOR UPDATE").param("id", id)
                    .query(Integer.class).optional();
        }
        return jdbc.sql(HEADER_SQL + " WHERE i.id = :id")
                .param("id", id)
                .query(Header.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Invoice not found"));
    }

    public List<LineView> lines(UUID invoiceId) {
        return jdbc.sql("""
                SELECT line_no, item_code, description, quantity, unit_price, discount_percent, tax_code,
                       business_line_id, income_account_id, net_amount, tax_amount, service_from, service_to
                FROM sales_invoice_lines WHERE invoice_id = :id ORDER BY line_no
                """)
                .param("id", invoiceId)
                .query(LineView.class)
                .list();
    }

    public Invoice get(UUID id) {
        return new Invoice(header(id, false), lines(id));
    }

    // ------------------------------------------------------------------------------------

    private DocumentMath.Totals calculate(UUID entityId, List<LineInput> lines) {
        var totals = DocumentMath.calculate(CountryPacks.of(entities.require(entityId).countryCode()), lines);
        for (var line : totals.lines()) {
            if (line.accountId() != null) {
                var account = accounts.requireActiveInEntity(line.accountId(), entityId);
                if (!account.type().equals("INCOME")) {
                    throw unprocessable("Line " + line.lineNo() + ": account " + account.code() + " is not an income account");
                }
            }
        }
        return totals;
    }

    /** The revenue arrangement an invoice bills, if any. */
    public UUID arrangementOf(UUID invoiceId) {
        return jdbc.sql("SELECT revenue_arrangement_id FROM sales_invoices WHERE id = :id").param("id", invoiceId)
                .query(UUID.class).optional().orElse(null);
    }

    private void insertLines(UUID invoiceId, UUID entityId, List<DocumentMath.Line> lines) {
        for (var l : lines) {
            jdbc.sql("""
                    INSERT INTO sales_invoice_lines (tenant_id, legal_entity_id, invoice_id, line_no, item_code,
                        description, quantity, unit_price, discount_percent, tax_code, business_line_id,
                        income_account_id, net_amount, tax_amount, service_from, service_to)
                    VALUES (:tenant, :entity, :invoice, :lineNo, :item, :description, :quantity, :price, :discount,
                        :tax, :businessLine, :account, :net, :vat, :serviceFrom, :serviceTo)
                    """)
                    .param("serviceFrom", l.serviceFrom())
                    .param("serviceTo", l.serviceTo())
                    .param("tenant", TenantContext.require())
                    .param("entity", entityId)
                    .param("invoice", invoiceId)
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
            throw new ApiException(HttpStatus.CONFLICT, "Invoice " + h.number() + " is " + h.status().toLowerCase());
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }

    static BigDecimal zeroIfNull(BigDecimal v) {
        return v == null ? Money.ZERO : v;
    }
}
