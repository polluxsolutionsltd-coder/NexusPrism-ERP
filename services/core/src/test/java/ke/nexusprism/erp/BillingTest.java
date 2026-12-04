package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

class BillingTest extends ApiTestSupport {

    private JsonNode platform(String method, String path, Object body, int expected) throws Exception {
        var req = request(HttpMethod.valueOf(method), path).header("X-Platform-Admin-Key", PLATFORM_KEY)
                .contentType(MediaType.APPLICATION_JSON).content(body == null ? "" : json.writeValueAsString(body));
        String content = mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return content.isBlank() ? null : json.readTree(content);
    }

    private JsonNode setSubscription(Tenant t, String plan, String status, LocalDate paidUntil, OffsetDateTime trialEnds)
            throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("planCode", plan, "billingCycle", "MONTHLY", "status", status));
        body.put("paidUntil", paidUntil == null ? null : paidUntil.toString());
        body.put("trialEndsAt", trialEnds == null ? null : trialEnds.toString());
        return platform("PUT", "/api/v1/platform/tenants/" + t.id() + "/subscription", body, 200);
    }

    private Map<String, Object> user(String email) {
        return Map.of("email", email, "fullName", "Person " + email, "password", "a-long-password-123",
                "roles", List.of("VIEWER"));
    }

    private Map<String, Object> company(String code) {
        return Map.of("code", code, "name", code + " Ltd", "baseCurrency", "KES", "countryCode", "KE");
    }

    @Test
    void workspaceChoosesAPlanPaysAndIsHeldToItsLimits() throws Exception {
        Tenant t = provisionTenant("bill");
        String admin = loginAdmin(t);
        String viewer = viewerToken(t);

        // Set up by the operator: never billed, no limits.
        JsonNode status = getJson(admin, "/api/v1/billing/status");
        assertThat(status.get("state").asString()).isEqualTo("COMPLIMENTARY");
        assertThat(status.at("/plan/code").asString()).isEqualTo("ENTERPRISE");
        send(admin, "POST", "/api/v1/billing/invoices", Map.of("planCode", "BUSINESS", "billingCycle", "MONTHLY"), 422);

        // Everyone can see the status; only billing.manage sees plans and invoices.
        assertThat(getJson(viewer, "/api/v1/billing/status").get("readOnly").asBoolean()).isFalse();
        send(viewer, "GET", "/api/v1/billing", null, 403);

        // A trial on Starter: one company, five active users (the admin and the viewer count).
        OffsetDateTime trialEnds = OffsetDateTime.now(ZoneOffset.UTC).plusDays(10);
        JsonNode trial = setSubscription(t, "STARTER", "TRIAL", null, trialEnds);
        assertThat(trial.get("state").asString()).isEqualTo("TRIAL");
        assertThat(trial.get("daysLeft").asInt()).isBetween(9, 10);
        send(admin, "POST", "/api/v1/legal-entities", company("SECOND"), 422);
        postJson(admin, "/api/v1/users", user("u1@bill.test"));
        postJson(admin, "/api/v1/users", user("u2@bill.test"));
        postJson(admin, "/api/v1/users", user("u3@bill.test"));
        JsonNode refused = send(admin, "POST", "/api/v1/users", user("u4@bill.test"), 422);
        assertThat(refused.get("detail").asString()).contains("5 active users");

        // Choosing a plan issues an invoice from the end of the trial; choosing again replaces it.
        JsonNode annual = postJson(admin, "/api/v1/billing/invoices", Map.of("planCode", "BUSINESS", "billingCycle", "ANNUAL"));
        assertThat(annual.get("status").asString()).isEqualTo("ISSUED");
        assertThat(annual.get("amount").decimalValue()).isEqualByComparingTo("200000");
        assertThat(annual.get("periodStart").asString()).isEqualTo(trialEnds.toLocalDate().toString());
        JsonNode monthly = postJson(admin, "/api/v1/billing/invoices", Map.of("planCode", "BUSINESS", "billingCycle", "MONTHLY"));
        assertThat(monthly.get("number").asString()).startsWith("NP-");
        JsonNode billing = getJson(admin, "/api/v1/billing");
        assertThat(billing.get("invoices").size()).isEqualTo(2);
        assertThat(billing.at("/invoices/1/status").asString()).isEqualTo("VOID");
        assertThat(billing.at("/usage/users").asLong()).isEqualTo(5);
        assertThat(billing.get("paymentInstructions").asString()).contains("invoice number");

        // The operator sees it waiting, and confirms the M-Pesa payment.
        boolean listed = false;
        for (JsonNode i : platform("GET", "/api/v1/platform/invoices?status=ISSUED", null, 200)) {
            listed |= i.at("/invoice/id").asString().equals(monthly.get("id").asString());
        }
        assertThat(listed).isTrue();
        JsonNode paid = platform("POST", "/api/v1/platform/tenants/" + t.id() + "/invoices/" + monthly.get("id").asString()
                + "/paid", Map.of("method", "M-Pesa", "reference", "SKL3H2X9QP"), 200);
        assertThat(paid.get("status").asString()).isEqualTo("PAID");
        status = getJson(admin, "/api/v1/billing/status");
        assertThat(status.get("state").asString()).isEqualTo("ACTIVE");
        assertThat(status.at("/plan/code").asString()).isEqualTo("BUSINESS");
        assertThat(status.get("paidUntil").asString()).isEqualTo(monthly.get("periodEnd").asString());
        platform("POST", "/api/v1/platform/tenants/" + t.id() + "/invoices/" + monthly.get("id").asString()
                + "/paid", Map.of("method", "M-Pesa"), 422);

        // Business allows three companies.
        postJson(admin, "/api/v1/legal-entities", company("SECOND"));

        // Overdue within the grace days: a warning, still working.
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        assertThat(setSubscription(t, "BUSINESS", "ACTIVE", today.minusDays(3), null).get("state").asString()).isEqualTo("OVERDUE");
        postJson(admin, "/api/v1/legal-entities", company("THIRD"));

        // Past the grace days: read-only, but still readable and still able to pay.
        JsonNode lapsed = setSubscription(t, "BUSINESS", "ACTIVE", today.minusDays(30), null);
        assertThat(lapsed.get("state").asString()).isEqualTo("LAPSED");
        assertThat(lapsed.get("readOnly").asBoolean()).isTrue();
        JsonNode blocked = send(admin, "POST", "/api/v1/users", user("u9@bill.test"), 402);
        assertThat(blocked.get("detail").asString()).contains("overdue");
        assertThat(getJson(admin, "/api/v1/legal-entities").size()).isEqualTo(3);
        postJson(admin, "/api/v1/billing/invoices", Map.of("planCode", "STARTER", "billingCycle", "MONTHLY"));

        // A trial that has ended is read-only too.
        JsonNode ended = setSubscription(t, "BUSINESS", "TRIAL", null, OffsetDateTime.now(ZoneOffset.UTC).minusDays(1));
        assertThat(ended.get("state").asString()).isEqualTo("TRIAL_ENDED");
        send(admin, "POST", "/api/v1/legal-entities", company("FOURTH"), 402);

        // The operator's billing endpoints need the key.
        mvc.perform(get("/api/v1/platform/invoices")).andExpect(status().isUnauthorized());
    }

    @Test
    void operatorMaintainsThePlanCatalogue() throws Exception {
        String code = "TEST_" + (System.nanoTime() % 100000);
        Map<String, Object> plan = new HashMap<>(Map.of("name", "Field team", "description", "Field service only",
                "currency", "KES", "monthlyPrice", 3000, "annualPrice", 30000, "maxUsers", 3, "maxCompanies", 1,
                "active", true, "sortOrder", 9));
        JsonNode saved = platform("PUT", "/api/v1/platform/plans/" + code, plan, 200);
        assertThat(saved.get("monthlyPrice").decimalValue()).isEqualByComparingTo("3000");
        plan.put("monthlyPrice", 3500);
        plan.put("active", false);
        saved = platform("PUT", "/api/v1/platform/plans/" + code, plan, 200);
        assertThat(saved.get("monthlyPrice").decimalValue()).isEqualByComparingTo("3500");
        assertThat(saved.get("active").asBoolean()).isFalse();
        platform("PUT", "/api/v1/platform/plans/bad-code", plan, 422);

        // An inactive plan is not offered to workspaces.
        Tenant t = provisionTenant("plans");
        setSubscription(t, "STARTER", "TRIAL", null, OffsetDateTime.now(ZoneOffset.UTC).plusDays(5));
        String admin = loginAdmin(t);
        for (JsonNode p : getJson(admin, "/api/v1/billing").get("plans")) {
            assertThat(p.get("code").asString()).isNotEqualTo(code);
        }
        send(admin, "POST", "/api/v1/billing/invoices", Map.of("planCode", code, "billingCycle", "MONTHLY"), 422);
    }
}
