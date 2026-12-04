package ke.nexusprism.erp.signup;

import java.time.OffsetDateTime;
import java.util.List;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The first steps in a new workspace, and whether each is done, for the Overview checklist. */
@RestController
@RequestMapping("/api/v1/onboarding")
public class OnboardingController {

    private final JdbcClient jdbc;

    public OnboardingController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Step(String key, String label, String hint, String link, boolean done) {
    }

    public record Onboarding(String signupSource, OffsetDateTime trialEndsAt, List<Step> steps, boolean complete) {
    }

    @GetMapping
    @Transactional(readOnly = true)
    public Onboarding onboarding() {
        var tenant = jdbc.sql("SELECT signup_source, trial_ends_at FROM tenants WHERE id = :t")
                .param("t", TenantContext.require())
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, OffsetDateTime.class)})
                .single();
        List<Step> steps = List.of(
                new Step("profile", "Complete your company profile",
                        "Address, phone and logo appear on every quotation and invoice.", "#/overview",
                        exists("SELECT 1 FROM legal_entities WHERE address IS NOT NULL OR phone IS NOT NULL")),
                new Step("team", "Add your colleagues",
                        "Give each person their own sign-in and the role that fits their job.", "#/overview",
                        count("SELECT count(*) FROM users") > 1),
                new Step("opening", "Enter opening balances",
                        "Import your trial balance as at the day you start, or post it as a journal.", "#/import/trial-balance",
                        exists("SELECT 1 FROM journal_entries WHERE source_type IN ('MANUAL', 'OPENING_BALANCE')")),
                new Step("customers", "Add your customers", "Customers you invoice, with their tax numbers. Import them from a spreadsheet.",
                        "#/import/customers", exists("SELECT 1 FROM customers WHERE internal_entity_id IS NULL")),
                new Step("items", "Add what you sell and buy", "Products, services and stock items. Import them from a spreadsheet.",
                        "#/import/items", exists("SELECT 1 FROM items")),
                new Step("invoice", "Send your first invoice", "Create and post a sales invoice.", "#/sales/invoices",
                        exists("SELECT 1 FROM sales_invoices WHERE status = 'POSTED'")));
        return new Onboarding((String) tenant[0], (OffsetDateTime) tenant[1], steps,
                steps.stream().allMatch(Step::done));
    }

    private boolean exists(String sql) {
        return jdbc.sql("SELECT EXISTS (" + sql + ")").query(Boolean.class).single();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }
}
