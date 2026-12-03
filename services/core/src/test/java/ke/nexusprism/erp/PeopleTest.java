package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class PeopleTest extends ApiTestSupport {

    private static JsonNode balance(JsonNode detail, String code) {
        for (JsonNode b : detail.get("balances")) {
            if (b.get("code").asString().equals(code)) {
                return b;
            }
        }
        throw new AssertionError("no balance " + code);
    }

    @Test
    void employeesLeaveAndCertifications() throws Exception {
        Tenant tenant = provisionTenant("hr");
        String admin = loginAdmin(tenant);
        UUID main = entityId(admin, "MAIN");
        String viewer = viewerToken(tenant);
        String viewerId = null;
        for (JsonNode u : getJson(admin, "/api/v1/users")) {
            if (u.get("email").asString().startsWith("viewer@")) {
                viewerId = u.get("id").asString();
            }
        }

        // Leave types come with the tenant.
        JsonNode types = getJson(admin, "/api/v1/hr/leave-types");
        assertThat(types.size()).isEqualTo(7);
        Map<String, String> type = new HashMap<>();
        types.forEach(t -> type.put(t.get("code").asString(), t.get("id").asString()));

        // Kenya's holidays for 2026 include Easter, worked out each year.
        JsonNode hols = send(admin, "POST", "/api/v1/hr/holidays/kenya?year=2026", null, 200);
        assertThat(hols.toString()).contains("2026-04-03").contains("Good Friday").contains("2026-04-06")
                .contains("2026-12-12");

        Map<String, Object> jane = new HashMap<>(Map.of("entityId", main, "code", "emp001", "name", "Jane Wanjiku",
                "jobTitle", "Cabling technician", "employmentType", "PERMANENT", "department", "Field services",
                "gender", "FEMALE", "kraPin", "A123456789Z", "nationalId", "28765432", "hireDate", "2026-03-15"));
        jane.put("userId", viewerId);
        send(admin, "POST", "/api/v1/hr/employees", Map.of("entityId", main, "code", "E9", "name", "Bad PIN",
                "kraPin", "12345"), 422);
        JsonNode created = postJson(admin, "/api/v1/hr/employees", jane);
        String janeId = created.at("/employee/id").asString();
        assertThat(created.at("/employee/code").asString()).isEqualTo("EMP001");
        // Joined in March: 10 months of 21 days, rounded down to the half day.
        assertThat(balance(created, "ANNUAL").get("entitlement").decimalValue()).isEqualByComparingTo("17.5");
        // Paternity leave does not apply to her.
        assertThat(created.get("balances").toString()).doesNotContain("PATERNITY");
        send(admin, "POST", "/api/v1/hr/employees", Map.of("entityId", main, "code", "EMP002", "name", "Same PIN",
                "kraPin", "A123456789Z"), 409);

        // HR details are not open to everyone, but her own record is.
        send(viewer, "GET", "/api/v1/hr/employees?entityId=" + main, null, 403);
        JsonNode me = getJson(viewer, "/api/v1/hr/me?entityId=" + main + "&year=2026");
        assertThat(me.at("/detail/employee/name").asString()).isEqualTo("Jane Wanjiku");
        assertThat(me.get("canApprove").asBoolean()).isFalse();

        // 1 to 8 April: Good Friday, Easter Monday and the weekend are not counted.
        assertThat(getJson(viewer, "/api/v1/hr/leave/days?leaveTypeId=" + type.get("ANNUAL")
                + "&startDate=2026-04-01&endDate=2026-04-08").get("days").asInt()).isEqualTo(4);
        JsonNode req = postJson(viewer, "/api/v1/hr/leave", Map.of("entityId", main, "leaveTypeId", type.get("ANNUAL"),
                "startDate", "2026-04-01", "endDate", "2026-04-08", "reason", "Family visit", "cover", "Peter"));
        assertThat(req.get("days").decimalValue()).isEqualByComparingTo("4");
        assertThat(req.get("status").asString()).isEqualTo("SUBMITTED");
        String reqId = req.get("id").asString();
        send(viewer, "POST", "/api/v1/hr/leave", Map.of("entityId", main, "leaveTypeId", type.get("SICK"),
                "startDate", "2026-04-07", "endDate", "2026-04-07"), 422);
        send(viewer, "POST", "/api/v1/hr/leave", Map.of("entityId", main, "leaveTypeId", type.get("ANNUAL"),
                "startDate", "2026-05-04", "endDate", "2026-06-05"), 422);
        send(viewer, "POST", "/api/v1/hr/leave", Map.of("entityId", main, "leaveTypeId", type.get("PATERNITY"),
                "startDate", "2026-07-01", "endDate", "2026-07-05"), 422);
        send(viewer, "POST", "/api/v1/hr/leave", Map.of("entityId", main, "leaveTypeId", type.get("ANNUAL"),
                "startDate", "2026-02-02", "endDate", "2026-02-03"), 422);
        send(viewer, "POST", "/api/v1/hr/leave/" + reqId + "/approve", null, 403);

        // The admin approves; a refusal needs a reason.
        send(admin, "POST", "/api/v1/hr/leave/" + reqId + "/reject", Map.of(), 422);
        assertThat(send(admin, "POST", "/api/v1/hr/leave/" + reqId + "/approve", Map.of(), 200).get("status").asString())
                .isEqualTo("APPROVED");
        send(admin, "POST", "/api/v1/hr/employees/" + janeId + "/leave-adjustments", Map.of("leaveTypeId",
                type.get("ANNUAL"), "leaveYear", 2026, "days", "3", "reason", "Brought over from old system"), 200);
        JsonNode annual = balance(getJson(admin, "/api/v1/hr/employees/" + janeId + "?year=2026"), "ANNUAL");
        assertThat(annual.get("taken").decimalValue()).isEqualByComparingTo("4");
        assertThat(annual.get("adjustments").decimalValue()).isEqualByComparingTo("3");
        assertThat(annual.get("remaining").decimalValue()).isEqualByComparingTo("16.5");

        // Who is away in April.
        JsonNode away = getJson(admin, "/api/v1/hr/leave?entityId=" + main + "&status=APPROVED&from=2026-04-01&to=2026-04-30");
        assertThat(away.size()).isEqualTo(1);

        // Certifications: lapsed and soon-to-lapse ones are flagged.
        LocalDate today = LocalDate.now();
        String certs = "/api/v1/hr/employees/" + janeId + "/certifications";
        send(admin, "POST", certs, Map.of("name", "Working at heights", "issuer", "DOSHS",
                "expiresOn", today.plusDays(30).toString()), 200);
        send(admin, "POST", certs, Map.of("name", "First aid", "expiresOn", today.minusDays(3).toString()), 200);
        send(admin, "POST", certs, Map.of("name", "Fluke CCTT", "expiresOn", today.plusYears(2).toString()), 200);
        send(admin, "POST", certs, Map.of("name", "Backwards", "issuedOn", "2026-05-01", "expiresOn", "2026-01-01"), 422);
        JsonNode due = getJson(admin, "/api/v1/hr/certifications/expiring?entityId=" + main);
        assertThat(due.size()).isEqualTo(2);
        assertThat(due.get(0).get("state").asString()).isEqualTo("EXPIRED");
        assertThat(due.get(1).get("state").asString()).isEqualTo("EXPIRING");
        assertThat(getJson(admin, "/api/v1/hr/employees?entityId=" + main).get(0).get("certificationsDue").asInt())
                .isEqualTo(2);

        // Leaving needs a reason and ends the record's active status.
        Map<String, Object> left = new HashMap<>(jane);
        left.put("endDate", today.minusDays(1).toString());
        send(admin, "PUT", "/api/v1/hr/employees/" + janeId, left, 422);
        left.put("endReason", "Resigned");
        JsonNode gone = send(admin, "PUT", "/api/v1/hr/employees/" + janeId, left, 200);
        assertThat(gone.at("/employee/isActive").asBoolean()).isFalse();
        assertThat(getJson(admin, "/api/v1/hr/certifications/expiring?entityId=" + main).size()).isZero();
        assertThat(getJson(admin, "/api/v1/hr/headcount?entityId=" + main).size()).isZero();
    }
}
