package ke.nexusprism.erp.billing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Subscription invoices: a workspace asks for one, pays it outside the system, and the operator confirms it. */
@Service
public class BillingService {

    private final JdbcClient jdbc;
    private final SubscriptionService subscriptions;
    private final BillingProperties properties;
    private final AuditService audit;
    private final TransactionTemplate tx;

    public BillingService(JdbcClient jdbc, SubscriptionService subscriptions, BillingProperties properties,
            AuditService audit, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.subscriptions = subscriptions;
        this.properties = properties;
        this.audit = audit;
        this.tx = tx;
    }

    public record Invoice(UUID id, String number, String planCode, String planName, String billingCycle,
            LocalDate periodStart, LocalDate periodEnd, BigDecimal amount, String currency, String status,
            OffsetDateTime issuedAt, LocalDate dueDate, OffsetDateTime paidAt, String paymentMethod,
            String paymentReference) {
    }

    private static final String INVOICE_SELECT = """
            SELECT i.id, i.number, i.plan_code, p.name AS plan_name, i.billing_cycle, i.period_start, i.period_end,
                   i.amount, i.currency, i.status, i.issued_at, i.due_date, i.paid_at, i.payment_method,
                   i.payment_reference
            FROM subscription_invoices i JOIN plans p ON p.code = i.plan_code
            """;

    /** The current workspace's invoices, newest first. */
    public List<Invoice> invoices() {
        return jdbc.sql(INVOICE_SELECT + " ORDER BY i.issued_at DESC").query(Invoice.class).list();
    }

    /**
     * Issues an invoice for a plan and cycle, replacing any invoice still waiting for payment. The period
     * starts when the trial or the paid period ends, or today if that has passed. Called in a transaction.
     */
    public Invoice request(String planCode, String cycle, UUID requestedBy) {
        var plan = subscriptions.plan(planCode);
        if (!plan.active()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The " + plan.name() + " plan is no longer offered");
        }
        var sub = subscriptions.current();
        if (sub.state().equals("COMPLIMENTARY")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "This workspace is not billed");
        }
        jdbc.sql("UPDATE subscription_invoices SET status = 'VOID' WHERE status = 'ISSUED'").update();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate start = today;
        if (sub.paidUntil() != null && !sub.paidUntil().isBefore(today)) {
            start = sub.paidUntil().plusDays(1);
        }
        if (sub.state().equals("TRIAL") && sub.trialEndsAt() != null) {
            LocalDate trialEnd = sub.trialEndsAt().toLocalDate();
            if (trialEnd.isAfter(start)) {
                start = trialEnd;
            }
        }
        LocalDate end = ("ANNUAL".equals(cycle) ? start.plusYears(1) : start.plusMonths(1)).minusDays(1);
        long seq = jdbc.sql("SELECT nextval('subscription_invoice_number')").query(Long.class).single();
        String number = "NP-%d-%05d".formatted(today.getYear(), seq);
        UUID id = jdbc.sql("""
                INSERT INTO subscription_invoices (tenant_id, number, plan_code, billing_cycle, period_start,
                    period_end, amount, currency, due_date, requested_by)
                VALUES (:tenant, :number, :plan, :cycle, :start, :end, :amount, :currency, :due, :by)
                RETURNING id
                """)
                .param("tenant", TenantContext.require()).param("number", number).param("plan", plan.code())
                .param("cycle", cycle).param("start", start).param("end", end).param("amount", plan.price(cycle))
                .param("currency", plan.currency()).param("due", today.plusDays(properties.dueDays()))
                .param("by", requestedBy)
                .query(UUID.class).single();
        audit.record(requestedBy, "SUBSCRIPTION_INVOICE_ISSUED", "subscription_invoice", id,
                Map.of("number", number, "plan", plan.code(), "cycle", cycle));
        return invoice(id);
    }

    /** Withdraws the current workspace's invoice that is waiting for payment. Called in a transaction. */
    public Invoice cancel(UUID id, UUID by) {
        int changed = jdbc.sql("UPDATE subscription_invoices SET status = 'VOID' WHERE id = :id AND status = 'ISSUED'")
                .param("id", id).update();
        if (changed == 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Only an invoice waiting for payment can be withdrawn");
        }
        audit.record(by, "SUBSCRIPTION_INVOICE_VOIDED", "subscription_invoice", id, Map.of());
        return invoice(id);
    }

    Invoice invoice(UUID id) {
        return jdbc.sql(INVOICE_SELECT + " WHERE i.id = :id").param("id", id).query(Invoice.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Invoice not found"));
    }

    /** Runs operator work as the given workspace, in one transaction. */
    public <T> T inTenant(UUID tenantId, Supplier<T> work) {
        return TenantContext.callAs(tenantId, () -> tx.execute(status -> work.get()));
    }

    /**
     * The operator confirms a payment: the invoice is paid, and the workspace moves to its plan and is paid
     * up to the end of the invoice's period.
     */
    public Invoice markPaid(UUID tenantId, UUID invoiceId, String method, String reference, LocalDate paidOn) {
        return inTenant(tenantId, () -> {
            Invoice invoice = invoice(invoiceId);
            if (!invoice.status().equals("ISSUED")) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Invoice " + invoice.number() + " is " + invoice.status());
            }
            OffsetDateTime paidAt = (paidOn == null ? LocalDate.now(ZoneOffset.UTC) : paidOn).atStartOfDay().atOffset(ZoneOffset.UTC);
            jdbc.sql("""
                    UPDATE subscription_invoices SET status = 'PAID', paid_at = :at, payment_method = :method,
                           payment_reference = :ref
                    WHERE id = :id
                    """).param("id", invoiceId).param("at", paidAt).param("method", method).param("ref", reference)
                    .update();
            jdbc.sql("""
                    UPDATE tenants SET plan_code = :plan, billing_cycle = :cycle, subscription_status = 'ACTIVE',
                           paid_until = greatest(coalesce(paid_until, :end), :end)
                    WHERE id = :tenant
                    """).param("plan", invoice.planCode()).param("cycle", invoice.billingCycle())
                    .param("end", invoice.periodEnd()).param("tenant", tenantId).update();
            audit.record(null, "SUBSCRIPTION_INVOICE_PAID", "subscription_invoice", invoiceId,
                    Map.of("number", invoice.number(), "method", method, "reference", reference == null ? "" : reference));
            return invoice(invoiceId);
        });
    }

    /** The operator voids an invoice, e.g. one raised by mistake. */
    public Invoice voidInvoice(UUID tenantId, UUID invoiceId) {
        return inTenant(tenantId, () -> cancel(invoiceId, null));
    }
}
