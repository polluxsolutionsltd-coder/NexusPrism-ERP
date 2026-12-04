package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

class BrandingTest extends ApiTestSupport {

    private JsonNode platform(String method, String path, Object body, int expected) throws Exception {
        var req = request(HttpMethod.valueOf(method), path).header("X-Platform-Admin-Key", PLATFORM_KEY)
                .contentType(MediaType.APPLICATION_JSON).content(body == null ? "" : json.writeValueAsString(body));
        String content = mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return content.isBlank() ? null : json.readTree(content);
    }

    private JsonNode publicLook(String query, int expected) throws Exception {
        String body = mvc.perform(get("/api/v1/branding/public?" + query)).andExpect(status().is(expected))
                .andReturn().getResponse().getContentAsString();
        return body.isBlank() ? null : json.readTree(body);
    }

    private static Map<String, Object> look(String name, String color, boolean hide) {
        Map<String, Object> m = new HashMap<>();
        m.put("appName", name);
        m.put("primaryColor", color);
        m.put("hidePoweredBy", hide);
        return m;
    }

    private void subscribe(Tenant t, String plan) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("planCode", plan, "billingCycle", "MONTHLY", "status", "ACTIVE"));
        body.put("paidUntil", java.time.LocalDate.now().plusMonths(1).toString());
        body.put("trialEndsAt", null);
        platform("PUT", "/api/v1/platform/tenants/" + t.id() + "/subscription", body, 200);
    }

    @Test
    void workspaceSetsItsOwnLookAndTheSignInPageShowsIt() throws Exception {
        Tenant t = provisionTenant("brand");
        String admin = loginAdmin(t);
        String viewer = viewerToken(t);

        // Out of the box: NexusPrism's own look, and the plan (complimentary, Enterprise) allows white-label.
        JsonNode start = getJson(viewer, "/api/v1/branding");
        assertThat(start.get("slug").asString()).isEqualTo(t.slug());
        assertThat(start.get("appName").isNull()).isTrue();
        assertThat(start.get("hasLogo").asBoolean()).isFalse();
        assertThat(start.get("whiteLabelAllowed").asBoolean()).isTrue();

        // Only administrators change it, and the colour must carry white text.
        send(viewer, "PUT", "/api/v1/branding", look("Acme ERP", "#0b5cad", false), 403);
        send(admin, "PUT", "/api/v1/branding", look("Acme ERP", "#0b5cad99", false), 400);
        send(admin, "PUT", "/api/v1/branding", look("Acme ERP", "#f5f5a0", false), 422);
        JsonNode saved = send(admin, "PUT", "/api/v1/branding", look("  Acme ERP ", "#0B5CAD", true), 200);
        assertThat(saved.get("appName").asString()).isEqualTo("Acme ERP");
        assertThat(saved.get("primaryColor").asString()).isEqualTo("#0b5cad");
        assertThat(saved.get("hidePoweredBy").asBoolean()).isTrue();

        // The sign-in page finds it by workspace address, before anyone signs in.
        JsonNode open = publicLook("slug=" + t.slug().toUpperCase(), 200);
        assertThat(open.get("appName").asString()).isEqualTo("Acme ERP");
        assertThat(open.get("primaryColor").asString()).isEqualTo("#0b5cad");
        assertThat(open.get("hidePoweredBy").asBoolean()).isTrue();
        publicLook("slug=no-such-workspace", 404);
        publicLook("", 400);

        // Logo: uploaded by an administrator, served without signing in.
        byte[] file;
        try (var in = new ClassPathResource("branding/pollux.jpg").getInputStream()) {
            file = in.readAllBytes();
        }
        mvc.perform(put("/api/v1/branding/logo").header("Authorization", bearer(viewer))
                .contentType(MediaType.IMAGE_JPEG).content(file)).andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/branding/logo").header("Authorization", bearer(admin))
                .contentType(MediaType.IMAGE_JPEG).content(file)).andExpect(status().isOk());
        assertThat(publicLook("slug=" + t.slug(), 200).get("hasLogo").asBoolean()).isTrue();
        byte[] served = mvc.perform(get("/api/v1/branding/public/logo?slug=" + t.slug())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(served.length).isGreaterThan(100);
        send(admin, "DELETE", "/api/v1/branding/logo", null, 200);
        mvc.perform(get("/api/v1/branding/public/logo?slug=" + t.slug())).andExpect(status().isNotFound());

        // On Business, the "Powered by" line comes back and cannot be hidden; the choice is kept for an upgrade.
        subscribe(t, "BUSINESS");
        JsonNode business = getJson(admin, "/api/v1/branding");
        assertThat(business.get("whiteLabelAllowed").asBoolean()).isFalse();
        assertThat(business.get("hidePoweredBy").asBoolean()).isFalse();
        assertThat(business.get("hidePoweredByWanted").asBoolean()).isTrue();
        assertThat(publicLook("slug=" + t.slug(), 200).get("hidePoweredBy").asBoolean()).isFalse();
        send(admin, "PUT", "/api/v1/branding", look("Acme ERP", "#0b5cad", true), 422);
        send(admin, "PUT", "/api/v1/branding", look("Acme ERP", "#2e7d32", false), 200);
        subscribe(t, "ENTERPRISE");
        send(admin, "PUT", "/api/v1/branding", look("Acme ERP", "#2e7d32", true), 200);

        // The operator connects the workspace's own domain; the sign-in page on it shows the look.
        String domain = "erp." + t.slug() + ".example.com";
        platform("PUT", "/api/v1/platform/tenants/" + t.id() + "/domain", Map.of("domain", "not a domain"), 422);
        platform("PUT", "/api/v1/platform/tenants/" + t.id() + "/domain", Map.of("domain", domain.toUpperCase()), 200);
        assertThat(getJson(admin, "/api/v1/branding").get("customDomain").asString()).isEqualTo(domain);
        JsonNode byHost = publicLook("host=" + domain, 200);
        assertThat(byHost.get("slug").asString()).isEqualTo(t.slug());
        assertThat(byHost.get("primaryColor").asString()).isEqualTo("#2e7d32");
        publicLook("host=other.example.com", 404);

        // Another workspace cannot take the same domain.
        Tenant other = provisionTenant("brand2");
        platform("PUT", "/api/v1/platform/tenants/" + other.id() + "/domain", Map.of("domain", domain), 409);

        // A suspended workspace has no sign-in page look.
        mvc.perform(post("/api/v1/platform/tenants/" + t.id() + "/suspend").header("X-Platform-Admin-Key", PLATFORM_KEY))
                .andExpect(status().is2xxSuccessful());
        publicLook("slug=" + t.slug(), 404);
        publicLook("host=" + domain, 404);
    }

    @Test
    void oneWorkspaceCannotSeeOrChangeAnothersLook() throws Exception {
        Tenant a = provisionTenant("looka");
        Tenant b = provisionTenant("lookb");
        String adminA = loginAdmin(a);
        String adminB = loginAdmin(b);
        send(adminA, "PUT", "/api/v1/branding", look("Alpha", "#c62828", false), 200);
        JsonNode seenByB = getJson(adminB, "/api/v1/branding");
        assertThat(seenByB.get("slug").asString()).isEqualTo(b.slug());
        assertThat(seenByB.get("appName").isNull()).isTrue();
        send(adminB, "PUT", "/api/v1/branding", look("Beta", null, false), 200);
        assertThat(getJson(adminA, "/api/v1/branding").get("appName").asString()).isEqualTo("Alpha");
        assertThat(publicLook("slug=" + b.slug(), 200).get("primaryColor").isNull()).isTrue();
    }
}
