package ke.nexusprism.erp;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Integration tests run against a real PostgreSQL 16 (see infra/db/init.sql), because the
 * tenant isolation being tested lives in the database. Each test uses fresh tenant slugs.
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class ApiTestSupport {

    protected static final String PLATFORM_KEY = "dev-only-platform-admin-key";
    protected static final String ADMIN_PASSWORD = "correct-horse-battery-staple";

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected ObjectMapper json;

    protected record Tenant(String slug, UUID id, String adminEmail) {
    }

    protected Tenant provisionTenant(String prefix) throws Exception {
        String slug = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
        String adminEmail = "admin@" + slug + ".test";
        var body = Map.of(
                "slug", slug,
                "name", prefix + " Group",
                "baseCurrency", "KES",
                "countryCode", "KE",
                "fiscalYearStartMonth", 1,
                "legalEntity", Map.of("code", "MAIN", "name", prefix + " Ltd", "taxPin", "P000000000A"),
                "admin", Map.of("email", adminEmail, "fullName", "Admin " + prefix, "password", ADMIN_PASSWORD));
        var result = mvc.perform(post("/api/v1/platform/tenants")
                        .header("X-Platform-Admin-Key", PLATFORM_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode node = json.readTree(result.getResponse().getContentAsString());
        return new Tenant(slug, UUID.fromString(node.get("tenantId").asString()), adminEmail);
    }

    protected String login(String tenantSlug, String email, String password) throws Exception {
        var result = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("tenant", tenantSlug, "email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString()).get("accessToken").asString();
    }

    protected String loginAdmin(Tenant tenant) throws Exception {
        return login(tenant.slug(), tenant.adminEmail(), ADMIN_PASSWORD);
    }

    protected static String bearer(String token) {
        return "Bearer " + token;
    }

    /** GET returning the parsed body; fails unless the response is 200. */
    protected JsonNode getJson(String token, String path) throws Exception {
        var result = mvc.perform(get(path).header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString());
    }

    /** POST a JSON body and expect the given status; returns the parsed body. */
    protected JsonNode send(String token, String method, String path, Object body, int expectedStatus) throws Exception {
        var request = request(HttpMethod.valueOf(method), path)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body == null ? "" : json.writeValueAsString(body));
        var result = mvc.perform(request).andExpect(status().is(expectedStatus)).andReturn();
        String content = result.getResponse().getContentAsString();
        return content.isBlank() ? null : json.readTree(content);
    }

    protected JsonNode postJson(String token, String path, Object body) throws Exception {
        return send(token, "POST", path, body, 201);
    }

    /** The id of the company with the given code. */
    protected UUID entityId(String token, String code) throws Exception {
        for (JsonNode e : getJson(token, "/api/v1/legal-entities")) {
            if (e.get("code").asString().equals(code)) {
                return UUID.fromString(e.get("id").asString());
            }
        }
        throw new AssertionError("No company " + code);
    }

    /** The id of the account with the given code in a company's chart. */
    protected UUID accountId(String token, UUID entityId, String code) throws Exception {
        for (JsonNode a : getJson(token, "/api/v1/accounting/accounts?entityId=" + entityId)) {
            if (a.get("code").asString().equals(code)) {
                return UUID.fromString(a.get("id").asString());
            }
        }
        throw new AssertionError("No account " + code);
    }

    /** Creates a VIEWER user and returns their token. */
    protected String viewerToken(Tenant tenant) throws Exception {
        String email = "viewer@" + tenant.slug() + ".test";
        postJson(loginAdmin(tenant), "/api/v1/users", Map.of(
                "email", email, "fullName", "Read Only", "password", "viewer-password-123", "roles", java.util.List.of("VIEWER")));
        return login(tenant.slug(), email, "viewer-password-123");
    }
}
