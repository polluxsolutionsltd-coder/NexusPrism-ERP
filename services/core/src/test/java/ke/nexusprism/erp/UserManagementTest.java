package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

class UserManagementTest extends ApiTestSupport {

    private String userId(String token, String email) throws Exception {
        for (JsonNode u : getJson(token, "/api/v1/users")) {
            if (u.get("email").asString().equals(email)) {
                return u.get("id").asString();
            }
        }
        throw new AssertionError("no user " + email);
    }

    private void loginFails(Tenant tenant, String email, String password) throws Exception {
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("tenant", tenant.slug(), "email", email, "password", password))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void adminsAddEditDisableAndResetUsers() throws Exception {
        Tenant tenant = provisionTenant("users");
        String admin = loginAdmin(tenant);
        String viewer = viewerToken(tenant);
        String email = "jane@" + tenant.slug() + ".test";

        JsonNode jane = postJson(admin, "/api/v1/users", Map.of(
                "email", email, "fullName", "Jane Wanjiru", "password", "temporary-pass-1", "roles", List.of("VIEWER")));
        String id = jane.get("id").asString();

        // The same email cannot be used twice, and the message says so (whatever the case).
        JsonNode dup = send(admin, "POST", "/api/v1/users", Map.of(
                "email", email.toUpperCase(), "fullName", "Other", "password", "temporary-pass-1", "roles", List.of("VIEWER")), 409);
        assertThat(dup.get("detail").asString()).contains("already a user with the email " + email);

        // Promote to admin and rename.
        JsonNode edited = send(admin, "PUT", "/api/v1/users/" + id,
                Map.of("fullName", "Jane W. Kamau", "roles", List.of("ADMIN"), "status", "ACTIVE"), 200);
        assertThat(edited.get("fullName").asString()).isEqualTo("Jane W. Kamau");
        assertThat(edited.get("roles").get(0).asString()).isEqualTo("ADMIN");

        // Reset the password: the old one stops working.
        send(admin, "POST", "/api/v1/users/" + id + "/password", Map.of("password", "short"), 400);
        send(admin, "POST", "/api/v1/users/" + id + "/password", Map.of("password", "brand-new-pass-2"), 200);
        loginFails(tenant, email, "temporary-pass-1");
        String janeToken = login(tenant.slug(), email, "brand-new-pass-2");

        // Disable: she can no longer sign in. Enable again: she can.
        send(admin, "PUT", "/api/v1/users/" + id, Map.of("fullName", "Jane W. Kamau", "roles", List.of("VIEWER"), "status", "DISABLED"), 200);
        loginFails(tenant, email, "brand-new-pass-2");
        send(admin, "PUT", "/api/v1/users/" + id, Map.of("fullName", "Jane W. Kamau", "roles", List.of("ADMIN"), "status", "ACTIVE"), 200);
        login(tenant.slug(), email, "brand-new-pass-2");

        // Admins cannot lock themselves out.
        String adminId = userId(admin, tenant.adminEmail());
        JsonNode self = send(admin, "PUT", "/api/v1/users/" + adminId,
                Map.of("fullName", "Admin", "roles", List.of("ADMIN"), "status", "DISABLED"), 422);
        assertThat(self.get("detail").asString()).contains("your own sign-in");
        send(admin, "PUT", "/api/v1/users/" + adminId, Map.of("fullName", "Admin", "roles", List.of("VIEWER")), 422);

        // Jane can demote the first admin, but the last active admin cannot be removed.
        send(janeToken, "PUT", "/api/v1/users/" + adminId, Map.of("fullName", "Admin", "roles", List.of("VIEWER")), 200);
        // (The first admin's token still carries the old permissions until it expires.)
        JsonNode keep = send(admin, "PUT", "/api/v1/users/" + id, Map.of("fullName", "Jane", "roles", List.of("VIEWER")), 422);
        assertThat(keep.get("detail").asString()).contains("at least one active administrator");
        JsonNode last = send(janeToken, "PUT", "/api/v1/users/" + id, Map.of("fullName", "Jane", "roles", List.of("VIEWER")), 422);
        assertThat(last.get("detail").asString()).contains("your own administrator role");

        // Unknown roles and viewers are refused.
        send(janeToken, "PUT", "/api/v1/users/" + id, Map.of("fullName", "Jane", "roles", List.of("NOPE")), 400);
        send(viewer, "POST", "/api/v1/users/" + id + "/password", Map.of("password", "brand-new-pass-3"), 403);
    }

    @Test
    void aSignInLinksToOneEmployeePerCompany() throws Exception {
        Tenant tenant = provisionTenant("signin");
        String admin = loginAdmin(tenant);
        UUID main = entityId(admin, "MAIN");
        String adminId = userId(admin, tenant.adminEmail());

        postJson(admin, "/api/v1/hr/employees", Map.of("entityId", main, "code", "E001", "name", "Peter Otieno", "userId", adminId));
        JsonNode clash = send(admin, "POST", "/api/v1/hr/employees",
                Map.of("entityId", main, "code", "E002", "name", "Mary Achieng", "userId", adminId), 409);
        assertThat(clash.get("detail").asString()).contains("already linked to Peter Otieno");

        // Saving Peter again with his own sign-in is fine.
        JsonNode peter = getJson(admin, "/api/v1/hr/employees?entityId=" + main).get(0);
        send(admin, "PUT", "/api/v1/hr/employees/" + peter.get("id").asString(),
                Map.of("entityId", main, "code", "E001", "name", "Peter Otieno", "userId", adminId, "jobTitle", "MD"), 200);
    }
}
