package ke.nexusprism.erp;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class AuthAndProvisioningTest extends ApiTestSupport {

    @Test
    void provisioningRequiresThePlatformKey() throws Exception {
        mvc.perform(post("/api/v1/platform/tenants").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/platform/tenants")
                        .header("X-Platform-Admin-Key", "wrong-key")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void provisionedAdminCanLogInAndSeeTheirProfile() throws Exception {
        Tenant tenant = provisionTenant("pollux");
        String token = loginAdmin(tenant);

        mvc.perform(get("/api/v1/me").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.email").value(tenant.adminEmail()))
                .andExpect(jsonPath("$.user.roles", hasItem("ADMIN")))
                .andExpect(jsonPath("$.tenantId").value(tenant.id().toString()))
                .andExpect(jsonPath("$.permissions", hasItems("users.manage", "audit.read")));

        mvc.perform(get("/api/v1/legal-entities").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].code").value("MAIN"));
    }

    @Test
    void wrongPasswordAndUnknownTenantAreRejected() throws Exception {
        Tenant tenant = provisionTenant("authfail");
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("tenant", tenant.slug(), "email", tenant.adminEmail(), "password", "nope"))))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("tenant", "no-such-tenant", "email", tenant.adminEmail(), "password", ADMIN_PASSWORD))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void requestsWithoutAValidTokenAreRejected() throws Exception {
        mvc.perform(get("/api/v1/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer not-a-token")).andExpect(status().isUnauthorized());
    }

    @Test
    void permissionsAreEnforcedPerRole() throws Exception {
        Tenant tenant = provisionTenant("rbac");
        String adminToken = loginAdmin(tenant);

        mvc.perform(post("/api/v1/users").header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "email", "viewer@" + tenant.slug() + ".test",
                                "fullName", "Read Only",
                                "password", "viewer-password-123",
                                "roles", List.of("VIEWER")))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roles[0]").value("VIEWER"));

        String viewerToken = login(tenant.slug(), "viewer@" + tenant.slug() + ".test", "viewer-password-123");

        mvc.perform(get("/api/v1/users").header("Authorization", bearer(viewerToken)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/legal-entities").header("Authorization", bearer(viewerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("code", "MIL", "name", "Millenium", "baseCurrency", "KES", "countryCode", "KE"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/audit-log").header("Authorization", bearer(viewerToken)))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminActionsAreAudited() throws Exception {
        Tenant tenant = provisionTenant("audit");
        String token = loginAdmin(tenant);
        mvc.perform(post("/api/v1/legal-entities").header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("code", "MIL", "name", "Millenium Instrumentation", "baseCurrency", "KES", "countryCode", "KE"))))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/v1/audit-log").header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].action", hasItems("TENANT_PROVISIONED", "LOGIN", "LEGAL_ENTITY_CREATED")));
    }

    @Test
    void duplicateLegalEntityCodeIsAConflict() throws Exception {
        Tenant tenant = provisionTenant("dup");
        String token = loginAdmin(tenant);
        var body = json.writeValueAsString(Map.of("code", "MAIN", "name", "Again", "baseCurrency", "KES", "countryCode", "KE"));
        mvc.perform(post("/api/v1/legal-entities").header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());
    }
}
