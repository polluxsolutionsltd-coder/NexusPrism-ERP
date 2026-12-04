package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class RolesAndAccessTest extends ApiTestSupport {

    private String userWithRoles(Tenant tenant, String name, String... roles) throws Exception {
        String email = name.toLowerCase().replace(' ', '.') + "@" + tenant.slug() + ".test";
        postJson(loginAdmin(tenant), "/api/v1/users", Map.of(
                "email", email, "fullName", name, "password", "a-long-password-1", "roles", List.of(roles)));
        return login(tenant.slug(), email, "a-long-password-1");
    }

    private static JsonNode role(JsonNode roles, String code) {
        for (JsonNode r : roles) {
            if (r.get("code").asString().equals(code)) {
                return r;
            }
        }
        throw new AssertionError("no role " + code);
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    @Test
    void organisationsStartWithDepartmentRolesAndEveryPermissionIsDescribed() throws Exception {
        Tenant tenant = provisionTenant("roles");
        String admin = loginAdmin(tenant);

        JsonNode roles = getJson(admin, "/api/v1/roles");
        List<String> codes = new ArrayList<>();
        roles.forEach(r -> codes.add(r.get("code").asString()));
        assertThat(codes).startsWith("ADMIN", "VIEWER").contains("FINANCE_MANAGER", "HR_MANAGER",
                "PROJECTS_DIRECTOR", "PROJECT_MANAGER", "SALES", "PROCUREMENT", "SERVICE_MANAGER", "STAFF");
        assertThat(role(roles, "HR_MANAGER").get("description").asString()).contains("view projects but not change");

        // Every permission any role holds is in the catalogue, with a label and level.
        JsonNode modules = getJson(admin, "/api/v1/permissions");
        Map<String, String> levels = new HashMap<>();
        modules.forEach(m -> m.get("permissions").forEach(p -> levels.put(p.get("code").asString(), p.get("level").asString())));
        roles.forEach(r -> assertThat(levels.keySet()).containsAll(strings(r.get("permissions"))));
        assertThat(levels).containsEntry("projects.read", "VIEW").containsEntry("projects.manage", "EDIT")
                .containsEntry("payroll.approve", "APPROVE");
        assertThat(levels.keySet()).containsAll(strings(role(roles, "ADMIN").get("permissions")));
    }

    @Test
    void anHrManagerCanViewProjectsButNotChangeThem() throws Exception {
        Tenant tenant = provisionTenant("hrmgr");
        String admin = loginAdmin(tenant);
        UUID main = entityId(admin, "MAIN");
        String project = postJson(admin, "/api/v1/projects", Map.of("entityId", main, "name", "Office LAN",
                "origin", "INTERNAL")).at("/project/id").asString();

        String hr = userWithRoles(tenant, "Hannah Hr", "HR_MANAGER");
        getJson(hr, "/api/v1/projects?entityId=" + main);
        getJson(hr, "/api/v1/projects/" + project);
        send(hr, "POST", "/api/v1/projects", Map.of("entityId", main, "name", "Not allowed", "origin", "INTERNAL"), 403);
        send(hr, "GET", "/api/v1/accounting/accounts?entityId=" + main, null, 403);

        // HR keeps employee records.
        postJson(hr, "/api/v1/hr/employees", Map.of("entityId", main, "code", "E001", "name", "Peter Otieno"));
    }

    @Test
    void aProjectsDirectorCannotChangeFinanceOrEmployeesButCanAskHr() throws Exception {
        Tenant tenant = provisionTenant("pdir");
        String admin = loginAdmin(tenant);
        UUID main = entityId(admin, "MAIN");
        UUID bank = accountId(admin, main, "1010");
        String peter = postJson(admin, "/api/v1/hr/employees", Map.of("entityId", main, "code", "E001",
                "name", "Peter Otieno", "jobTitle", "Technician")).at("/employee/id").asString();

        String director = userWithRoles(tenant, "Dan Director", "PROJECTS_DIRECTOR");
        String hr = userWithRoles(tenant, "Hannah Hr", "HR_MANAGER");

        // Projects: yes. Finance and payroll: no.
        postJson(director, "/api/v1/projects", Map.of("entityId", main, "name", "Comms room", "origin", "INTERNAL"));
        send(director, "POST", "/api/v1/accounting/journals", Map.of("entityId", main, "date", LocalDate.now().toString(),
                "memo", "Not allowed", "lines", List.of(
                        Map.of("accountId", bank, "debit", "1", "credit", "0"),
                        Map.of("accountId", bank, "debit", "0", "credit", "1"))), 403);
        send(director, "GET", "/api/v1/payroll/runs?entityId=" + main, null, 403);

        // Employees: can look, cannot edit directly, including through project staff.
        getJson(director, "/api/v1/hr/employees/" + peter);
        Map<String, Object> changed = new HashMap<>(Map.of("entityId", main, "code", "E001", "name", "Peter Otieno",
                "jobTitle", "Senior technician"));
        send(director, "PUT", "/api/v1/hr/employees/" + peter, changed, 403);
        JsonNode refused = send(director, "PUT", "/api/v1/projects/staff/" + peter, Map.of("entityId", main,
                "code", "E001", "name", "Peter Otieno", "jobTitle", "Senior technician", "costRate", "500"), 403);
        assertThat(refused.get("detail").asString()).contains("HR");
        // Rates are the projects side's to set.
        send(director, "PUT", "/api/v1/projects/staff/" + peter, Map.of("entityId", main,
                "code", "E001", "name", "Peter Otieno", "jobTitle", "Technician", "costRate", "500"), 200);

        // ...so they ask HR. Nothing changes until HR approves.
        send(director, "POST", "/api/v1/hr/employees/" + peter + "/change-requests",
                Map.of("changes", Map.of("entityId", main, "code", "E001", "name", "Peter Otieno", "jobTitle", "Technician"),
                        "reason", "No change"), 422);
        JsonNode request = postJson(director, "/api/v1/hr/employees/" + peter + "/change-requests",
                Map.of("changes", changed, "reason", "Promoted after the Safaricom project"));
        String requestId = request.get("id").asString();
        assertThat(request.get("status").asString()).isEqualTo("PENDING");
        assertThat(request.at("/changes/0/label").asString()).isEqualTo("Job title");
        assertThat(request.at("/changes/0/from").asString()).isEqualTo("Technician");
        assertThat(request.at("/changes/0/to").asString()).isEqualTo("Senior technician");
        assertThat(getJson(admin, "/api/v1/hr/employees/" + peter).at("/employee/jobTitle").asString()).isEqualTo("Technician");

        // The director cannot approve it; HR can, and sees it in their list.
        send(director, "POST", "/api/v1/hr/change-requests/" + requestId + "/approve", Map.of(), 403);
        assertThat(getJson(hr, "/api/v1/hr/change-requests?entityId=" + main + "&status=PENDING").size()).isEqualTo(1);

        // HR's own edit in the meantime is kept: only the requested field is written.
        send(hr, "PUT", "/api/v1/hr/employees/" + peter, Map.of("entityId", main, "code", "E001", "name", "Peter Otieno",
                "jobTitle", "Technician", "phone", "0722000000"), 200);
        JsonNode approved = send(hr, "POST", "/api/v1/hr/change-requests/" + requestId + "/approve",
                Map.of("note", "Confirmed with the MD"), 200);
        assertThat(approved.get("status").asString()).isEqualTo("APPROVED");
        JsonNode now = getJson(admin, "/api/v1/hr/employees/" + peter).get("employee");
        assertThat(now.get("jobTitle").asString()).isEqualTo("Senior technician");
        assertThat(now.get("phone").asString()).isEqualTo("0722000000");
        send(hr, "POST", "/api/v1/hr/change-requests/" + requestId + "/approve", Map.of(), 422);

        // A rejection needs a reason; the requester sees the outcome in their own list.
        Map<String, Object> other = new HashMap<>(changed);
        other.put("jobTitle", "Site lead");
        String second = postJson(director, "/api/v1/hr/employees/" + peter + "/change-requests",
                Map.of("changes", other, "reason", "Leads the Mombasa site")).get("id").asString();
        send(hr, "POST", "/api/v1/hr/change-requests/" + second + "/reject", Map.of(), 422);
        send(hr, "POST", "/api/v1/hr/change-requests/" + second + "/reject", Map.of("note", "Not yet, at review time"), 200);
        JsonNode mine = getJson(director, "/api/v1/hr/change-requests?entityId=" + main);
        assertThat(mine.size()).isEqualTo(2);

        // HR cannot approve a request they made themselves.
        String own = postJson(hr, "/api/v1/hr/employees/" + peter + "/change-requests",
                Map.of("changes", other, "reason", "Testing")).get("id").asString();
        send(hr, "POST", "/api/v1/hr/change-requests/" + own + "/approve", Map.of(), 403);
        // Only the requester can withdraw, and the director only sees their own requests.
        send(director, "POST", "/api/v1/hr/change-requests/" + own + "/cancel", null, 403);
        assertThat(getJson(director, "/api/v1/hr/change-requests?entityId=" + main).size()).isEqualTo(2);
        send(hr, "POST", "/api/v1/hr/change-requests/" + own + "/cancel", null, 200);

        // People without any HR access cannot ask.
        String sales = userWithRoles(tenant, "Sam Sales", "SALES");
        send(sales, "POST", "/api/v1/hr/employees/" + peter + "/change-requests",
                Map.of("changes", other, "reason", "x"), 403);
    }

    @Test
    void administratorsCreateEditAndRemoveRoles() throws Exception {
        Tenant tenant = provisionTenant("rolesedit");
        String admin = loginAdmin(tenant);
        UUID main = entityId(admin, "MAIN");

        JsonNode created = postJson(admin, "/api/v1/roles", Map.of("name", "Site foreman",
                "description", "Field lead", "permissions", List.of("projects.read", "timesheets.record", "entities.read")));
        String id = created.get("id").asString();
        assertThat(created.get("code").asString()).isEqualTo("SITE_FOREMAN");
        assertThat(created.get("system").asBoolean()).isFalse();
        send(admin, "POST", "/api/v1/roles", Map.of("name", "Site foreman", "permissions", List.of("projects.read")), 409);
        send(admin, "POST", "/api/v1/roles", Map.of("name", "Bad", "permissions", List.of("projects.everything")), 400);

        // A role takes effect at its holder's next sign-in.
        String sup = userWithRoles(tenant, "Sue Supervisor", "SITE_FOREMAN");
        send(sup, "POST", "/api/v1/projects", Map.of("entityId", main, "name", "No", "origin", "INTERNAL"), 403);
        send(admin, "PUT", "/api/v1/roles/" + id, Map.of("name", "Site foreman",
                "permissions", List.of("projects.read", "projects.manage", "timesheets.record", "entities.read")), 200);
        sup = login(tenant.slug(), "sue.supervisor@" + tenant.slug() + ".test", "a-long-password-1");
        postJson(sup, "/api/v1/projects", Map.of("entityId", main, "name", "Yes", "origin", "INTERNAL"));

        // In use: cannot be removed. Built-in roles never can; the administrator role cannot be narrowed.
        JsonNode inUse = send(admin, "DELETE", "/api/v1/roles/" + id, null, 422);
        assertThat(inUse.get("detail").asString()).contains("1 person still has");
        JsonNode roles = getJson(admin, "/api/v1/roles");
        send(admin, "DELETE", "/api/v1/roles/" + role(roles, "SALES").get("id").asString(), null, 422);
        send(admin, "PUT", "/api/v1/roles/" + role(roles, "ADMIN").get("id").asString(),
                Map.of("name", "Admin", "permissions", List.of("projects.read")), 422);
        // Department roles can be adjusted.
        send(admin, "PUT", "/api/v1/roles/" + role(roles, "SALES").get("id").asString(), Map.of("name", "Sales team",
                "permissions", List.of("sales.read", "sales.manage", "entities.read")), 200);

        String unused = postJson(admin, "/api/v1/roles", Map.of("name", "Temp", "permissions", List.of("sales.read")))
                .get("id").asString();
        send(admin, "DELETE", "/api/v1/roles/" + unused, null, 204);

        // Only administrators manage roles.
        send(sup, "POST", "/api/v1/roles", Map.of("name", "Mine", "permissions", List.of("projects.read")), 403);
    }

    @Test
    void nobodyCanHandOutAccessTheyDoNotHave() throws Exception {
        Tenant tenant = provisionTenant("escalate");
        String admin = loginAdmin(tenant);
        postJson(admin, "/api/v1/roles", Map.of("name", "User admin",
                "permissions", List.of("users.read", "users.manage", "roles.read", "roles.manage", "entities.read", "sales.read")));
        String userAdmin = userWithRoles(tenant, "Una Useradmin", "USER_ADMIN");

        JsonNode refused = send(userAdmin, "POST", "/api/v1/users", Map.of("email", "x@" + tenant.slug() + ".test",
                "fullName", "X", "password", "a-long-password-1", "roles", List.of("ADMIN")), 403);
        assertThat(refused.get("detail").asString()).contains("only give access you have yourself");
        send(userAdmin, "POST", "/api/v1/users", Map.of("email", "y@" + tenant.slug() + ".test",
                "fullName", "Y", "password", "a-long-password-1", "roles", List.of("VIEWER")), 403);
        postJson(userAdmin, "/api/v1/roles", Map.of("name", "Sales viewer", "permissions", List.of("sales.read")));
        send(userAdmin, "POST", "/api/v1/roles", Map.of("name", "Payroll", "permissions", List.of("payroll.approve")), 403);
        postJson(userAdmin, "/api/v1/users", Map.of("email", "z@" + tenant.slug() + ".test",
                "fullName", "Z", "password", "a-long-password-1", "roles", List.of("SALES_VIEWER")));
    }

    @Test
    void departmentsHaveHeadsAndSubordinatesThatAdministratorsCanReshape() throws Exception {
        Tenant tenant = provisionTenant("hierarchy");
        String admin = loginAdmin(tenant);
        JsonNode roles = getJson(admin, "/api/v1/roles");

        JsonNode hrHead = role(roles, "HR_MANAGER");
        JsonNode officer = role(roles, "HR_OFFICER");
        assertThat(hrHead.get("department").asString()).isEqualTo("Human resources");
        assertThat(hrHead.get("reportsToId").isNull()).isTrue();
        assertThat(officer.get("reportsToId").asString()).isEqualTo(hrHead.get("id").asString());
        assertThat(officer.get("reportsToName").asString()).isEqualTo("HR manager");
        assertThat(role(roles, "SITE_SUPERVISOR").get("reportsToName").asString()).isEqualTo("Project manager");
        assertThat(role(roles, "SALES").get("name").asString()).isEqualTo("Sales executive");
        // Every built-in role sits in a department.
        roles.forEach(r -> assertThat(r.get("department").isNull()).as(r.get("code").asString()).isFalse());

        // A new subordinate role under the HR officer, with its own title and job description.
        String hrId = hrHead.get("id").asString();
        String officerId = officer.get("id").asString();
        JsonNode clerk = postJson(admin, "/api/v1/roles", Map.of("name", "HR clerk", "department", "Human resources",
                "reportsToId", officerId, "description", "Files contracts and keeps leave records",
                "permissions", List.of("entities.read", "hr.read")));
        assertThat(clerk.get("reportsToName").asString()).isEqualTo("HR officer");

        // No loops: the HR manager cannot report to someone below them.
        JsonNode loop = send(admin, "PUT", "/api/v1/roles/" + hrId, Map.of("name", "HR manager", "department", "Human resources",
                "reportsToId", clerk.get("id").asString(), "permissions", strings(hrHead.get("permissions"))), 422);
        assertThat(loop.get("detail").asString()).contains("already reports");
        // A role others report to cannot be removed.
        send(admin, "DELETE", "/api/v1/roles/" + officerId, null, 422);

        // The administrator's title and job description can change; its access cannot.
        JsonNode adminRole = role(roles, "ADMIN");
        JsonNode renamed = send(admin, "PUT", "/api/v1/roles/" + adminRole.get("id").asString(), Map.of("name", "Managing director",
                "department", "Management", "description", "Runs the group", "permissions", strings(adminRole.get("permissions"))), 200);
        assertThat(renamed.get("name").asString()).isEqualTo("Managing director");

        // People see their own role title, department, head and job description.
        String hannah = userWithRoles(tenant, "Hannah Officer", "HR_OFFICER");
        JsonNode me = getJson(hannah, "/api/v1/me").get("roles").get(0);
        assertThat(me.get("name").asString()).isEqualTo("HR officer");
        assertThat(me.get("department").asString()).isEqualTo("Human resources");
        assertThat(me.get("reportsTo").asString()).isEqualTo("HR manager");
        assertThat(me.get("jobDescription").asString()).contains("employee records");
    }
}
