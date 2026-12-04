package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.licensing.Licence;
import ke.nexusprism.erp.licensing.LicenceCodec;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * An on-premise installation: a signed licence from Pollux decides its limits, and an expired or
 * missing licence makes it read-only. The test build carries a test key pair in place of Pollux's.
 */
@TestPropertySource(properties = {"nexusprism.deployment.mode=ON_PREMISE",
        "nexusprism.deployment.signing-key=" + OnPremiseLicenceTest.TEST_SIGNING_KEY})
class OnPremiseLicenceTest extends ApiTestSupport {

    /** The test key pair's private half (src/test/resources/licensing), never Pollux's own. */
    static final String TEST_SIGNING_KEY = "MC4CAQAwBQYDK2VwBCIEIJ2FrUJIVr5ertk3tjp55ZNXjpAmCrqiVmFqHsdFZ76n";

    private JsonNode platform(String method, String path, Object body, int expected) throws Exception {
        var req = request(HttpMethod.valueOf(method), path).header("X-Platform-Admin-Key", PLATFORM_KEY)
                .contentType(MediaType.APPLICATION_JSON).content(body == null ? "" : json.writeValueAsString(body));
        String content = mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return content.isBlank() ? null : json.readTree(content);
    }

    /** A licence signed directly, for dates the issuing form refuses (already expired). */
    private String signed(LocalDate expires, int graceDays, int workspaces) throws Exception {
        Licence l = new Licence(UUID.randomUUID().toString(), "Test Mining Ltd", "Enterprise", null, null, workspaces,
                true, LocalDate.now(ZoneOffset.UTC).minusYears(1), expires, graceDays, null);
        return LicenceCodec.sign(l, LicenceCodec.privateKey(TEST_SIGNING_KEY), json);
    }

    private JsonNode install(String key, int expected) throws Exception {
        return platform("PUT", "/api/v1/platform/licence", Map.of("licence", key), expected);
    }

    private static Map<String, Object> user(String email) {
        return Map.of("email", email, "fullName", "Person " + email, "password", "a-long-password-123",
                "roles", List.of("VIEWER"));
    }

    private static Map<String, Object> customer(String code) {
        return Map.of("code", code, "name", code + " Ltd", "currency", "KES", "paymentTermsDays", 30);
    }

    @Test
    void theLicenceGovernsTheInstallation() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        // Expired past its grace days: everything can be seen, nothing changed.
        JsonNode expired = install(signed(today.minusDays(30), 14, 1000), 200);
        assertThat(expired.get("state").asString()).isEqualTo("EXPIRED");
        assertThat(expired.get("readOnly").asBoolean()).isTrue();
        assertThat(expired.at("/licence/customer").asString()).isEqualTo("Test Mining Ltd");

        Tenant t = provisionTenant("onprem");
        String admin = loginAdmin(t);
        JsonNode refused = send(admin, "POST", "/api/v1/sales/customers", customer("C1"), 402);
        assertThat(refused.get("detail").asString()).contains("licence has expired");
        assertThat(getJson(admin, "/api/v1/billing/status").get("state").asString()).isEqualTo("LICENCE_EXPIRED");
        assertThat(getJson(admin, "/api/v1/licence").get("state").asString()).isEqualTo("EXPIRED");

        // A key that was changed after it was signed, or is not a key at all, is refused.
        String good = signed(today.plusDays(100), 14, 1000);
        String[] parts = good.split("\\.");
        String forged = parts[0] + "." + parts[1].substring(0, parts[1].length() - 2) + "xx." + parts[2];
        assertThat(install(forged, 422).get("detail").asString()).contains("not issued by Pollux");
        assertThat(install("hello", 422).get("detail").asString()).contains("NPLIC1");

        // Within the grace days: still working, with a warning.
        install(signed(today.minusDays(3), 14, 1000), 200);
        JsonNode grace = getJson(admin, "/api/v1/billing/status");
        assertThat(grace.get("state").asString()).isEqualTo("LICENCE_GRACE");
        assertThat(grace.get("readOnly").asBoolean()).isFalse();
        send(admin, "POST", "/api/v1/sales/customers", customer("C2"), 201);

        // Pollux issues a licence from its operator console, and the customer's IT team installs it.
        Map<String, Object> issue = new HashMap<>();
        issue.put("customer", "Test Mining Ltd");
        issue.put("plan", "Business");
        issue.put("maxUsers", 3);
        issue.put("maxCompanies", 1);
        issue.put("maxWorkspaces", 1000);
        issue.put("whiteLabel", false);
        issue.put("expiresOn", today.plusDays(20).toString());
        issue.put("graceDays", 14);
        issue.put("supportUntil", today.plusDays(20).toString());
        issue.put("notes", "Pilot year");
        JsonNode issued = platform("POST", "/api/v1/platform/licences", issue, 201);
        String key = issued.get("licence").asString();
        assertThat(key).startsWith("NPLIC1.");
        JsonNode register = platform("GET", "/api/v1/platform/licences", null, 200);
        assertThat(register.get("canIssue").asBoolean()).isTrue();
        assertThat(register.get("licences").get(0).get("customer").asString()).isEqualTo("Test Mining Ltd");
        issue.put("expiresOn", today.minusDays(1).toString());
        platform("POST", "/api/v1/platform/licences", issue, 400);

        JsonNode checked = platform("POST", "/api/v1/platform/licence/check", Map.of("licence", key), 200);
        assertThat(checked.get("plan").asString()).isEqualTo("Business");
        // Line breaks from an email are fine.
        JsonNode installed = install(key.substring(0, 40) + "\n" + key.substring(40), 200);
        assertThat(installed.get("state").asString()).isEqualTo("EXPIRING");
        assertThat(installed.get("daysLeft").asInt()).isEqualTo(20);
        assertThat(installed.get("source").asString()).isEqualTo("database");

        // Its limits apply to the workspace: three users, one company, no white-label.
        JsonNode status = getJson(admin, "/api/v1/billing/status");
        assertThat(status.get("state").asString()).isEqualTo("LICENSED");
        assertThat(status.at("/plan/name").asString()).isEqualTo("Business");
        postJson(admin, "/api/v1/users", user("u1@onprem.test"));
        postJson(admin, "/api/v1/users", user("u2@onprem.test"));
        assertThat(send(admin, "POST", "/api/v1/users", user("u3@onprem.test"), 422).get("detail").asString())
                .contains("licence with more users");
        send(admin, "POST", "/api/v1/legal-entities",
                Map.of("code", "SECOND", "name", "Second Ltd", "baseCurrency", "KES", "countryCode", "KE"), 422);
        Map<String, Object> look = new HashMap<>();
        look.put("appName", "Mine ERP");
        look.put("primaryColor", null);
        look.put("hidePoweredBy", true);
        send(admin, "PUT", "/api/v1/branding", look, 422);

        // No monthly plans and no sign-up on someone's own servers.
        send(admin, "POST", "/api/v1/billing/invoices", Map.of("planCode", "BUSINESS", "billingCycle", "MONTHLY"), 409);
        String signup = mvc.perform(get("/api/v1/signup")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(json.readTree(signup).get("enabled").asBoolean()).isFalse();

        // The licence caps the number of workspaces.
        install(signed(today.plusDays(100), 14, 1), 200);
        Map<String, Object> second = Map.of("slug", "onprem-two-" + UUID.randomUUID().toString().substring(0, 6),
                "name", "Second", "baseCurrency", "KES", "countryCode", "KE", "fiscalYearStartMonth", 1,
                "legalEntity", Map.of("code", "MAIN", "name", "Second Ltd"),
                "admin", Map.of("email", "a@two.test", "fullName", "Admin", "password", "correct-horse-battery"));
        assertThat(platform("POST", "/api/v1/platform/tenants", second, 422).get("detail").asString())
                .contains("allows 1 workspace");
    }
}
