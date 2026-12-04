package ke.nexusprism.erp.billing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.licensing.LicenceService;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** A workspace's plan and whether it is paid up: what it may add, and whether it may change anything. */
@Service
public class SubscriptionService {

    private final JdbcClient jdbc;
    private final BillingProperties properties;
    private final LicenceService licences;

    public SubscriptionService(JdbcClient jdbc, BillingProperties properties, LicenceService licences) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.licences = licences;
    }

    public record Plan(String code, String name, String description, String currency, BigDecimal monthlyPrice,
            BigDecimal annualPrice, Integer maxUsers, Integer maxCompanies, boolean active, int sortOrder,
            boolean whiteLabel) {

        public BigDecimal price(String cycle) {
            return "ANNUAL".equals(cycle) ? annualPrice : monthlyPrice;
        }
    }

    /**
     * Where a workspace stands.
     *
     * @param state    COMPLIMENTARY, TRIAL, TRIAL_ENDED, ACTIVE, OVERDUE (paid period over, within the grace
     *                 days), LAPSED (grace over) or CANCELLED; on an on-premise installation LICENSED,
     *                 LICENCE_GRACE, LICENCE_EXPIRED or UNLICENSED
     * @param readOnly whether changes are refused until the workspace pays
     * @param daysLeft days left in the trial or the paid period (negative once over), null if it never ends
     */
    public record Subscription(Plan plan, String billingCycle, String status, OffsetDateTime trialEndsAt,
            LocalDate paidUntil, String state, boolean readOnly, Integer daysLeft, int graceDays) {
    }

    record Row(String planCode, String billingCycle, String subscriptionStatus, OffsetDateTime trialEndsAt,
            LocalDate paidUntil) {
    }

    public List<Plan> plans(boolean activeOnly) {
        return jdbc.sql("SELECT * FROM plans" + (activeOnly ? " WHERE active" : "") + " ORDER BY sort_order, code")
                .query(Plan.class).list();
    }

    public Plan plan(String code) {
        return jdbc.sql("SELECT * FROM plans WHERE code = :code").param("code", code).query(Plan.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "No plan " + code));
    }

    /** The current request's workspace. */
    public Subscription current() {
        return of(TenantContext.require());
    }

    public Subscription of(UUID tenantId) {
        if (licences.onPremise()) {
            return licensed();
        }
        Row row = TenantContext.callAs(tenantId, () -> jdbc.sql("""
                SELECT plan_code, billing_cycle, subscription_status, trial_ends_at, paid_until
                FROM tenants WHERE id = :id
                """).param("id", tenantId).query(Row.class).single());
        return evaluate(row, plan(row.planCode()), LocalDate.now(ZoneOffset.UTC));
    }

    /** On an on-premise installation every workspace is governed by the installation's licence. */
    private Subscription licensed() {
        LicenceService.Status st = licences.status();
        var l = st.licence();
        String state = switch (st.state()) {
            case "LICENSED", "EXPIRING" -> "LICENSED";
            case "GRACE" -> "LICENCE_GRACE";
            case "EXPIRED" -> "LICENCE_EXPIRED";
            default -> "UNLICENSED";
        };
        Plan plan = l == null
                ? new Plan("UNLICENSED", "No licence", "", "", BigDecimal.ZERO, BigDecimal.ZERO, null, null, true, 0, false)
                : new Plan("LICENSED", l.plan(), "Licensed to " + l.customer(), "", BigDecimal.ZERO, BigDecimal.ZERO,
                        l.maxUsers(), l.maxCompanies(), true, 0, l.whiteLabel());
        return new Subscription(plan, "LICENCE", "LICENSED", null, l == null ? null : l.expiresOn(), state,
                st.readOnly(), st.daysLeft(), l == null ? 0 : l.graceDays());
    }

    Subscription evaluate(Row row, Plan plan, LocalDate today) {
        String state;
        Integer daysLeft = null;
        switch (row.subscriptionStatus()) {
            case "TRIAL" -> {
                if (row.trialEndsAt() == null) {
                    state = "TRIAL";
                } else {
                    daysLeft = (int) ChronoUnit.DAYS.between(today, row.trialEndsAt().toLocalDate());
                    state = row.trialEndsAt().isAfter(OffsetDateTime.now()) ? "TRIAL" : "TRIAL_ENDED";
                }
            }
            case "ACTIVE" -> {
                if (row.paidUntil() == null) {
                    state = "ACTIVE";
                } else {
                    daysLeft = (int) ChronoUnit.DAYS.between(today, row.paidUntil());
                    if (!today.isAfter(row.paidUntil())) {
                        state = "ACTIVE";
                    } else if (!today.isAfter(row.paidUntil().plusDays(properties.graceDays()))) {
                        state = "OVERDUE";
                    } else {
                        state = "LAPSED";
                    }
                }
            }
            case "CANCELLED" -> state = "CANCELLED";
            default -> state = "COMPLIMENTARY";
        }
        boolean readOnly = state.equals("TRIAL_ENDED") || state.equals("LAPSED") || state.equals("CANCELLED");
        return new Subscription(plan, row.billingCycle(), row.subscriptionStatus(), row.trialEndsAt(),
                row.paidUntil(), state, readOnly, daysLeft, properties.graceDays());
    }

    public record Usage(long users, long companies) {
    }

    /** Active people and companies in the current workspace. */
    public Usage usage() {
        long users = jdbc.sql("SELECT count(*) FROM users WHERE status = 'ACTIVE'").query(Long.class).single();
        long companies = jdbc.sql("SELECT count(*) FROM legal_entities").query(Long.class).single();
        return new Usage(users, companies);
    }

    /** Refuses another active user when the plan's limit is reached. */
    public void requireRoomForUser() {
        Plan plan = current().plan();
        if (plan.maxUsers() != null && usage().users() >= plan.maxUsers()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The " + plan.name() + " plan allows "
                    + plan.maxUsers() + " active users. Disable someone or " + (licences.onPremise()
                    ? "ask Pollux for a licence with more users." : "move to a bigger plan under Billing."));
        }
    }

    /** Refuses another company when the plan's limit is reached. */
    public void requireRoomForCompany() {
        Plan plan = current().plan();
        if (plan.maxCompanies() != null && usage().companies() >= plan.maxCompanies()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The " + plan.name() + " plan allows "
                    + plan.maxCompanies() + (plan.maxCompanies() == 1 ? " company" : " companies")
                    + (licences.onPremise() ? ". Ask Pollux for a licence with more companies."
                            : ". Move to a bigger plan under Billing to add another."));
        }
    }
}
