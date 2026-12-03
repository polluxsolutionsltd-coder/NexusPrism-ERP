package ke.nexusprism.erp.purchasing;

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
 * Money paid to suppliers, allocated to their posted bills.
 *
 * <p>As a withholding agent, the company may pay part of a bill to KRA instead of to the
 * supplier: withholding VAT and withholding income tax. Those amounts settle the bill too,
 * and are held as liabilities to KRA until remitted.
 *
 * <p>The payable is cleared at each bill's own exchange rate; the difference from the
 * payment's rate is a realised exchange gain or loss.
 */
@Service
public class SupplierPaymentService {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AccountRepository accounts;
    private final SequenceService sequences;
    private final LedgerService ledger;
    private final SupplierBillService bills;
    private final AuditService audit;

    public SupplierPaymentService(JdbcClient jdbc, LegalEntityRepository entities, AccountRepository accounts,
            SequenceService sequences, LedgerService ledger, SupplierBillService bills, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.accounts = accounts;
        this.sequences = sequences;
        this.ledger = ledger;
        this.bills = bills;
        this.audit = audit;
    }

    public record PaymentInput(UUID entityId, UUID supplierId, LocalDate paymentDate, String currency,
            BigDecimal exchangeRate, String method, String reference, UUID bankAccountId, BigDecimal amount,
            BigDecimal withheldVat, BigDecimal withheldTax, UUID businessLineId, List<Allocation> allocations) {
    }

    public record Allocation(UUID billId, BigDecimal amount) {
    }

    public UUID record(PaymentInput in) {
        var entity = entities.require(in.entityId());
        var supplier = SupplierController.find(jdbc, in.supplierId());
        LocalDate date = in.paymentDate() != null ? in.paymentDate() : LocalDate.now();
        String currency = in.currency() == null || in.currency().isBlank() ? supplier.currency() : in.currency().toUpperCase();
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
            throw unprocessable("The payment amount must be above zero");
        }
        if (in.allocations() == null || in.allocations().isEmpty()) {
            throw unprocessable("Allocate the payment to at least one invoice");
        }

        UUID id = UUID.randomUUID();
        String number = sequences.next(in.entityId(), "PAY");
        String memo = "Payment " + number + " · " + supplier.name();

        // Clear each invoice at its own rate.
        List<DraftLine> lines = new ArrayList<>();
        BigDecimal allocated = Money.ZERO;
        BigDecimal payableCleared = Money.ZERO;
        var seen = new HashSet<UUID>();
        var billLines = new ArrayList<UUID>();
        List<Allocation> allocations = new ArrayList<>();
        for (Allocation a : in.allocations()) {
            BigDecimal amount = Money.of(a.amount());
            if (amount.signum() <= 0) {
                continue;
            }
            if (!seen.add(a.billId())) {
                throw unprocessable("A bill can only be allocated once per payment");
            }
            var inv = bills.header(a.billId(), true);
            if (!inv.legalEntityId().equals(in.entityId()) || !inv.supplierId().equals(supplier.id())
                    || !inv.status().equals("POSTED")) {
                throw unprocessable("Bill " + inv.number() + " is not a posted bill of this supplier and company");
            }
            if (!inv.currency().equals(currency)) {
                throw unprocessable("Bill " + inv.number() + " is in " + inv.currency() + ", not " + currency);
            }
            if (amount.compareTo(inv.balanceDue()) > 0) {
                throw unprocessable("Allocation to " + inv.number() + " (" + amount + ") is more than its balance ("
                        + inv.balanceDue() + ")");
            }
            BigDecimal before = inv.total().subtract(inv.balanceDue());
            BigDecimal base = DocumentMath.settlementInBase(before, amount, inv.exchangeRate());
            lines.add(DraftLine.debit(inv.payableAccountId(), null, inv.number(), base));
            payableCleared = payableCleared.add(base);
            allocated = allocated.add(amount);
            allocations.add(new Allocation(inv.id(), amount));
            billLines.add(inv.businessLineId());
            jdbc.sql("UPDATE supplier_bills SET amount_paid = amount_paid + :amount WHERE id = :id")
                    .param("amount", amount).param("id", inv.id()).update();
        }
        if (allocated.compareTo(settled) != 0) {
            throw unprocessable("Allocations (" + allocated + ") must equal the cash paid plus tax withheld ("
                    + settled + ")");
        }

        BigDecimal cashBase = DocumentMath.toBase(cash, rate);
        BigDecimal wVatBase = DocumentMath.toBase(wVat, rate);
        BigDecimal wTaxBase = DocumentMath.toBase(wTax, rate);
        lines.add(DraftLine.credit(bank.id(), null, memo, cashBase));
        lines.add(DraftLine.credit(accounts.requireSystem(in.entityId(), "WHT_VAT_PAYABLE").id(), null,
                "VAT withheld from supplier", wVatBase));
        lines.add(DraftLine.credit(accounts.requireSystem(in.entityId(), "WHT_PAYABLE").id(), null,
                "Income tax withheld from supplier", wTaxBase));
        // Clearing more payable than we pay out (in base) is a gain; less is a loss.
        BigDecimal fx = payableCleared.subtract(cashBase).subtract(wVatBase).subtract(wTaxBase);
        if (fx.signum() != 0) {
            UUID fxAccount = accounts.requireSystem(in.entityId(), "FX_GAIN_LOSS").id();
            lines.add(fx.signum() > 0 ? DraftLine.credit(fxAccount, null, "Exchange gain", fx)
                    : DraftLine.debit(fxAccount, null, "Exchange loss", fx.negate()));
        }

        UUID businessLine = in.businessLineId() != null ? BusinessLines.requireActive(jdbc, in.businessLineId())
                : BusinessLines.common(billLines);
        var entry = ledger.post(new LedgerService.JournalDraft(in.entityId(), date, memo, "SUPPLIER_PAYMENT", id,
                null, lines));
        jdbc.sql("""
                INSERT INTO supplier_payments (id, tenant_id, legal_entity_id, number, supplier_id, payment_date,
                    currency, exchange_rate, method, reference, bank_account_id, amount, withheld_vat, withheld_tax,
                    journal_entry_id, created_by, business_line_id)
                VALUES (:id, :tenant, :entity, :number, :supplier, :date, :currency, :rate, :method, :reference,
                    :bank, :amount, :wVat, :wTax, :entry, :user, :businessLine)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", in.entityId())
                .param("number", number)
                .param("supplier", supplier.id())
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
                    INSERT INTO payment_allocations (tenant_id, legal_entity_id, payment_id, bill_id, amount)
                    VALUES (:tenant, :entity, :payment, :invoice, :amount)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", in.entityId())
                    .param("payment", id)
                    .param("invoice", a.billId())
                    .param("amount", a.amount() == null ? null : Money.of(a.amount()))
                    .update();
        }
        audit.record(AuthenticatedUser.userId(), "PAYMENT_RECORDED", "supplier_payment", id,
                Map.of("number", number, "amount", cash.toPlainString(), "currency", currency));
        return id;
    }

    public record PaymentView(UUID id, UUID legalEntityId, String number, UUID supplierId, String supplierName,
            LocalDate paymentDate, String currency, BigDecimal exchangeRate, String method, String reference,
            UUID bankAccountId, String bankAccountName, BigDecimal amount, BigDecimal withheldVat,
            BigDecimal withheldTax, UUID journalEntryId, OffsetDateTime createdAt, UUID businessLineId,
            String businessLineName) {
    }

    public record AllocationView(UUID billId, String billNumber, BigDecimal amount) {
    }

    public record Payment(PaymentView payment, List<AllocationView> allocations) {
    }

    static final String SELECT = """
            SELECT r.id, r.legal_entity_id, r.number, r.supplier_id, c.name AS supplier_name, r.payment_date,
                   r.currency, r.exchange_rate, r.method, r.reference, r.bank_account_id, a.name AS bank_account_name,
                   r.amount, r.withheld_vat, r.withheld_tax, r.journal_entry_id, r.created_at,
                   r.business_line_id, bl.name AS business_line_name
            FROM supplier_payments r
            JOIN suppliers c ON c.id = r.supplier_id
            JOIN accounts a ON a.id = r.bank_account_id
            LEFT JOIN business_lines bl ON bl.id = r.business_line_id
            """;

    public List<PaymentView> list(UUID entityId, UUID businessLineId) {
        return jdbc.sql(SELECT + """
                 WHERE r.legal_entity_id = :entity
                   AND (CAST(:businessLine AS uuid) IS NULL OR r.business_line_id = :businessLine)
                 ORDER BY r.payment_date DESC, r.number DESC LIMIT 500
                """)
                .param("entity", entityId)
                .param("businessLine", businessLineId)
                .query(PaymentView.class)
                .list();
    }

    public Payment get(UUID id) {
        var payment = jdbc.sql(SELECT + " WHERE r.id = :id")
                .param("id", id)
                .query(PaymentView.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Payment not found"));
        var allocations = jdbc.sql("""
                SELECT pa.bill_id, i.number AS bill_number, pa.amount
                FROM payment_allocations pa JOIN supplier_bills i ON i.id = pa.bill_id
                WHERE pa.payment_id = :id ORDER BY i.number
                """)
                .param("id", id)
                .query(AllocationView.class)
                .list();
        return new Payment(payment, allocations);
    }

    private static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
