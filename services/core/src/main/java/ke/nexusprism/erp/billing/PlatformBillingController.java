package ke.nexusprism.erp.billing;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The operator's side of billing: the plan catalogue, every workspace's invoices, and confirming payments. */
@RestController
@RequestMapping("/api/v1/platform")
public class PlatformBillingController {

    private final JdbcClient jdbc;
    private final SubscriptionService subscriptions;
    private final BillingService billing;
    private final AuditService audit;

    public PlatformBillingController(JdbcClient jdbc, SubscriptionService subscriptions, BillingService billing,
            AuditService audit) {
        this.jdbc = jdbc;
        this.subscriptions = subscriptions;
        this.billing = billing;
        this.audit = audit;
    }

    @GetMapping("/plans")
    public List<SubscriptionService.Plan> plans() {
        return subscriptions.plans(false);
    }

    public record PlanRequest(@NotBlank String name, String description,
            @NotBlank @Pattern(regexp = "[A-Za-z]{3}") String currency,
            @NotNull @Min(0) BigDecimal monthlyPrice, @NotNull @Min(0) BigDecimal annualPrice,
            @Min(1) Integer maxUsers, @Min(1) Integer maxCompanies, boolean active, int sortOrder,
            Boolean whiteLabel) {
    }

    /**
     * Adds a plan or changes one. A price change applies to invoices issued from now on. Leaving out
     * whiteLabel keeps the plan's current setting.
     */
    @PutMapping("/plans/{code}")
    public SubscriptionService.Plan savePlan(@PathVariable String code, @Valid @RequestBody PlanRequest r) {
        if (!code.matches("[A-Z][A-Z0-9_]{1,30}")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "A plan code is capital letters, digits and _");
        }
        jdbc.sql("""
                INSERT INTO plans (code, name, description, currency, monthly_price, annual_price, max_users,
                                   max_companies, active, sort_order, white_label)
                VALUES (:code, :name, :description, :currency, :monthly, :annual, :users, :companies, :active, :sort,
                        coalesce(:whiteLabel, false))
                ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, description = EXCLUDED.description,
                    currency = EXCLUDED.currency, monthly_price = EXCLUDED.monthly_price,
                    annual_price = EXCLUDED.annual_price, max_users = EXCLUDED.max_users,
                    max_companies = EXCLUDED.max_companies, active = EXCLUDED.active, sort_order = EXCLUDED.sort_order,
                    white_label = coalesce(:whiteLabel, plans.white_label)
                """)
                .param("code", code).param("name", r.name().trim())
                .param("description", r.description() == null ? "" : r.description().trim())
                .param("currency", r.currency().toUpperCase()).param("monthly", r.monthlyPrice())
                .param("annual", r.annualPrice()).param("users", r.maxUsers()).param("companies", r.maxCompanies())
                .param("active", r.active()).param("sort", r.sortOrder()).param("whiteLabel", r.whiteLabel())
                .update();
        return subscriptions.plan(code);
    }

    public record TenantInvoice(UUID tenantId, String tenantName, String tenantSlug, BillingService.Invoice invoice) {
    }

    record TenantRef(UUID id, String name, String slug) {
    }

    /** Invoices across every workspace, newest first; status=ISSUED lists those waiting for payment. */
    @GetMapping("/invoices")
    public List<TenantInvoice> invoices(@RequestParam(required = false) String status) {
        List<TenantRef> tenants = jdbc.sql("SELECT id, name, slug FROM platform_tenant_summaries()")
                .query(TenantRef.class).list();
        List<TenantInvoice> all = new ArrayList<>();
        for (TenantRef t : tenants) {
            billing.inTenant(t.id(), () -> billing.invoices()).stream()
                    .filter(i -> status == null || status.isBlank() || i.status().equalsIgnoreCase(status))
                    .forEach(i -> all.add(new TenantInvoice(t.id(), t.name(), t.slug(), i)));
        }
        all.sort(Comparator.comparing((TenantInvoice i) -> i.invoice().issuedAt()).reversed());
        return all;
    }

    public record Payment(@NotBlank String method, String reference, LocalDate paidOn) {
    }

    /** Confirms a payment received outside the system, by bank transfer or M-Pesa. */
    @PostMapping("/tenants/{tenantId}/invoices/{invoiceId}/paid")
    public BillingService.Invoice paid(@PathVariable UUID tenantId, @PathVariable UUID invoiceId,
            @Valid @RequestBody Payment payment) {
        return billing.markPaid(tenantId, invoiceId, payment.method().trim(),
                payment.reference() == null ? null : payment.reference().trim(), payment.paidOn());
    }

    @PostMapping("/tenants/{tenantId}/invoices/{invoiceId}/void")
    public BillingService.Invoice voidInvoice(@PathVariable UUID tenantId, @PathVariable UUID invoiceId) {
        return billing.voidInvoice(tenantId, invoiceId);
    }

    public record SubscriptionRequest(@NotBlank String planCode,
            @NotBlank @Pattern(regexp = "MONTHLY|ANNUAL") String billingCycle,
            @NotBlank @Pattern(regexp = "COMPLIMENTARY|TRIAL|ACTIVE|CANCELLED") String status,
            LocalDate paidUntil, OffsetDateTime trialEndsAt) {
    }

    /** Sets a workspace's plan and subscription by hand: extend a trial, give a free month, cancel. */
    @PutMapping("/tenants/{tenantId}/subscription")
    public SubscriptionService.Subscription setSubscription(@PathVariable UUID tenantId,
            @Valid @RequestBody SubscriptionRequest r) {
        subscriptions.plan(r.planCode());
        return billing.inTenant(tenantId, () -> {
            int changed = jdbc.sql("""
                    UPDATE tenants SET plan_code = :plan, billing_cycle = :cycle, subscription_status = :status,
                           paid_until = :paidUntil, trial_ends_at = coalesce(:trialEndsAt, trial_ends_at)
                    WHERE id = :id
                    """).param("plan", r.planCode()).param("cycle", r.billingCycle()).param("status", r.status())
                    .param("paidUntil", r.paidUntil()).param("trialEndsAt", r.trialEndsAt()).param("id", tenantId)
                    .update();
            if (changed == 0) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Workspace not found");
            }
            audit.record(null, "SUBSCRIPTION_CHANGED", "tenant", tenantId, Map.of("plan", r.planCode(),
                    "cycle", r.billingCycle(), "status", r.status(),
                    "paidUntil", r.paidUntil() == null ? "" : r.paidUntil().toString()));
            return subscriptions.of(tenantId);
        });
    }
}
