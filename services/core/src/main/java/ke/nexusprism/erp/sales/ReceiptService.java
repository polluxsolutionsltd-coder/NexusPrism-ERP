package ke.nexusprism.erp.sales;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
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
import ke.nexusprism.erp.documents.DocumentMath;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Money received from customers, allocated to their posted invoices.
 *
 * <p>Kenyan customers who are withholding agents pay part of an invoice to KRA instead of
 * to us: withholding VAT and withholding income tax. Those amounts settle the invoice too,
 * and are held as receivables from KRA until the certificates are claimed.
 *
 * <p>The receivable is cleared at each invoice's own exchange rate; the difference from the
 * receipt's rate is a realised exchange gain or loss.
 */
@Service
public class ReceiptService {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AccountRepository accounts;
    private final SequenceService sequences;
    private final LedgerService ledger;
    private final SalesInvoiceService invoices;
    private final AuditService audit;

    public ReceiptService(JdbcClient jdbc, LegalEntityRepository entities, AccountRepository accounts,
            SequenceService sequences, LedgerService ledger, SalesInvoiceService invoices, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.accounts = accounts;
        this.sequences = sequences;
        this.ledger = ledger;
        this.invoices = invoices;
        this.audit = audit;
    }

    public record ReceiptInput(UUID entityId, UUID customerId, LocalDate receiptDate, String currency,
            BigDecimal exchangeRate, String method, String reference, UUID bankAccountId, BigDecimal amount,
            BigDecimal withheldVat, BigDecimal withheldTax, UUID businessLineId, List<Allocation> allocations) {
    }

    public record Allocation(UUID invoiceId, BigDecimal amount) {
    }

    public UUID record(ReceiptInput in) {
        var entity = entities.require(in.entityId());
        var customer = CustomerController.find(jdbc, in.customerId());
        LocalDate date = in.receiptDate() != null ? in.receiptDate() : LocalDate.now();
        String currency = in.currency() == null || in.currency().isBlank() ? customer.currency() : in.currency().toUpperCase();
        BigDecimal rate = DocumentMath.exchangeRate(currency, entity.baseCurrency(), in.exchangeRate());
        var bank = accounts.requireActiveInEntity(in.bankAccountId(), in.entityId());
        if (!bank.isBank()) {
            throw unprocessable("Account " + bank.code() + " is not a bank, cash or M-PESA account");
        }
        BigDecimal cash = Money.of(in.amount());
        BigDecimal wVat = Money.of(in.withheldVat());
        BigDecimal wTax = Money.of(in.withheldTax());
        if (cash.signum() < 0 || wVat.signum() < 0 || wTax.signum() < 0) {
            throw unprocessable("Amounts cannot be negative");
        }
        BigDecimal settled = cash.add(wVat).add(wTax);
        if (settled.signum() == 0) {
            throw unprocessable("The receipt amount must be above zero");
        }
        if (in.allocations() == null || in.allocations().isEmpty()) {
            throw unprocessable("Allocate the receipt to at least one invoice");
        }

        UUID id = UUID.randomUUID();
        String number = sequences.next(in.entityId(), "RCT");
        String memo = "Receipt " + number + " · " + customer.name();

        // Clear each invoice at its own rate.
        List<DraftLine> lines = new ArrayList<>();
        BigDecimal allocated = Money.ZERO;
        BigDecimal receivableCleared = Money.ZERO;
        var seen = new HashSet<UUID>();
        var invoiceLines = new ArrayList<UUID>();
        List<Allocation> allocations = new ArrayList<>();
        for (Allocation a : in.allocations()) {
            BigDecimal amount = Money.of(a.amount());
            if (amount.signum() <= 0) {
                continue;
            }
            if (!seen.add(a.invoiceId())) {
                throw unprocessable("An invoice can only be allocated once per receipt");
            }
            var inv = invoices.header(a.invoiceId(), true);
            if (!inv.legalEntityId().equals(in.entityId()) || !inv.customerId().equals(customer.id())
                    || !inv.kind().equals("INVOICE") || !inv.status().equals("POSTED")) {
                throw unprocessable("Invoice " + inv.number() + " is not a posted invoice of this customer and company");
            }
            if (!inv.currency().equals(currency)) {
                throw unprocessable("Invoice " + inv.number() + " is in " + inv.currency() + ", not " + currency);
            }
            if (amount.compareTo(inv.balanceDue()) > 0) {
                throw unprocessable("Allocation to " + inv.number() + " (" + amount + ") is more than its balance ("
                        + inv.balanceDue() + ")");
            }
            BigDecimal before = inv.amountPaid().add(inv.amountCredited());
            BigDecimal base = DocumentMath.settlementInBase(before, amount, inv.exchangeRate());
            lines.add(DraftLine.credit(inv.receivableAccountId(), null, inv.number(), base));
            receivableCleared = receivableCleared.add(base);
            allocated = allocated.add(amount);
            allocations.add(new Allocation(inv.id(), amount));
            invoiceLines.add(inv.businessLineId());
            jdbc.sql("UPDATE sales_invoices SET amount_paid = amount_paid + :amount WHERE id = :id")
                    .param("amount", amount).param("id", inv.id()).update();
        }
        if (allocated.compareTo(settled) != 0) {
            throw unprocessable("Allocations (" + allocated + ") must equal the cash received plus tax withheld ("
                    + settled + ")");
        }

        // A receipt for invoices of one business line belongs to it, unless another was chosen.
        UUID businessLine = in.businessLineId() != null ? BusinessLines.requireActive(jdbc, in.businessLineId())
                : BusinessLines.common(invoiceLines);

        BigDecimal cashBase = DocumentMath.toBase(cash, rate);
        BigDecimal wVatBase = DocumentMath.toBase(wVat, rate);
        BigDecimal wTaxBase = DocumentMath.toBase(wTax, rate);
        lines.add(DraftLine.debit(bank.id(), null, memo, cashBase));
        lines.add(DraftLine.debit(accounts.requireSystem(in.entityId(), "WHT_VAT_RECEIVABLE").id(), null,
                "VAT withheld by customer", wVatBase));
        lines.add(DraftLine.debit(accounts.requireSystem(in.entityId(), "WHT_RECEIVABLE").id(), null,
                "Income tax withheld by customer", wTaxBase));
        BigDecimal fx = receivableCleared.subtract(cashBase).subtract(wVatBase).subtract(wTaxBase);
        if (fx.signum() != 0) {
            UUID fxAccount = accounts.requireSystem(in.entityId(), "FX_GAIN_LOSS").id();
            lines.add(fx.signum() > 0 ? DraftLine.debit(fxAccount, null, "Exchange loss", fx)
                    : DraftLine.credit(fxAccount, null, "Exchange gain", fx.negate()));
        }

        var entry = ledger.post(new LedgerService.JournalDraft(in.entityId(), date, memo, "CUSTOMER_RECEIPT", id,
                null, lines));
        jdbc.sql("""
                INSERT INTO customer_receipts (id, tenant_id, legal_entity_id, number, customer_id, receipt_date,
                    currency, exchange_rate, method, reference, bank_account_id, amount, withheld_vat, withheld_tax,
                    journal_entry_id, created_by, business_line_id)
                VALUES (:id, :tenant, :entity, :number, :customer, :date, :currency, :rate, :method, :reference,
                    :bank, :amount, :wVat, :wTax, :entry, :user, :businessLine)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", in.entityId())
                .param("number", number)
                .param("customer", customer.id())
                .param("date", date)
                .param("currency", currency)
                .param("rate", rate)
                .param("method", in.method() == null ? "BANK_TRANSFER" : in.method())
                .param("reference", in.reference())
                .param("bank", bank.id())
                .param("amount", cash)
                .param("wVat", wVat)
                .param("wTax", wTax)
                .param("entry", entry.id())
                .param("user", AuthenticatedUser.userIdOrNull())
                .param("businessLine", businessLine)
                .update();
        for (Allocation a : allocations) {
            jdbc.sql("""
                    INSERT INTO receipt_allocations (tenant_id, legal_entity_id, receipt_id, invoice_id, amount)
                    VALUES (:tenant, :entity, :receipt, :invoice, :amount)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", in.entityId())
                    .param("receipt", id)
                    .param("invoice", a.invoiceId())
                    .param("amount", a.amount() == null ? null : Money.of(a.amount()))
                    .update();
        }
        audit.record(AuthenticatedUser.userId(), "RECEIPT_RECORDED", "customer_receipt", id,
                Map.of("number", number, "amount", cash.toPlainString(), "currency", currency));
        return id;
    }

    public record ReceiptView(UUID id, UUID legalEntityId, String number, UUID customerId, String customerName,
            LocalDate receiptDate, String currency, BigDecimal exchangeRate, String method, String reference,
            UUID bankAccountId, String bankAccountName, BigDecimal amount, BigDecimal withheldVat,
            BigDecimal withheldTax, UUID journalEntryId, OffsetDateTime createdAt, UUID businessLineId,
            String businessLineName) {
    }

    public record AllocationView(UUID invoiceId, String invoiceNumber, BigDecimal amount) {
    }

    public record Receipt(ReceiptView receipt, List<AllocationView> allocations) {
    }

    static final String SELECT = """
            SELECT r.id, r.legal_entity_id, r.number, r.customer_id, c.name AS customer_name, r.receipt_date,
                   r.currency, r.exchange_rate, r.method, r.reference, r.bank_account_id, a.name AS bank_account_name,
                   r.amount, r.withheld_vat, r.withheld_tax, r.journal_entry_id, r.created_at,
                   r.business_line_id, bl.name AS business_line_name
            FROM customer_receipts r
            JOIN customers c ON c.id = r.customer_id
            JOIN accounts a ON a.id = r.bank_account_id
            LEFT JOIN business_lines bl ON bl.id = r.business_line_id
            """;

    public List<ReceiptView> list(UUID entityId, UUID businessLineId) {
        return jdbc.sql(SELECT + """
                 WHERE r.legal_entity_id = :entity
                   AND (CAST(:businessLine AS uuid) IS NULL OR r.business_line_id = :businessLine)
                 ORDER BY r.receipt_date DESC, r.number DESC LIMIT 500
                """)
                .param("entity", entityId)
                .param("businessLine", businessLineId)
                .query(ReceiptView.class)
                .list();
    }

    public Receipt get(UUID id) {
        var receipt = jdbc.sql(SELECT + " WHERE r.id = :id")
                .param("id", id)
                .query(ReceiptView.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Receipt not found"));
        var allocations = jdbc.sql("""
                SELECT ra.invoice_id, i.number AS invoice_number, ra.amount
                FROM receipt_allocations ra JOIN sales_invoices i ON i.id = ra.invoice_id
                WHERE ra.receipt_id = :id ORDER BY i.number
                """)
                .param("id", id)
                .query(AllocationView.class)
                .list();
        return new Receipt(receipt, allocations);
    }

    private static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
