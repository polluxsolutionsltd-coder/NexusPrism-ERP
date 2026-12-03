package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class ProjectBillingTest extends ApiTestSupport {

    @Test
    void milestonesRetainersTimeAndSprints() throws Exception {
        Tenant tenant = provisionTenant("billing");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        String customer = postJson(token, "/api/v1/sales/customers", Map.of("code", "KPA", "name", "Kenya Ports",
                "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        String project = postJson(token, "/api/v1/projects", Map.of("entityId", main, "name", "Port app",
                "origin", "CUSTOMER", "customerId", customer, "contractValue", "1000000")).at("/project/id").asString();
        String base = "/api/v1/projects/" + project + "/billing";

        // Milestones are invoiced once accepted, and once only.
        JsonNode ms = postJson(token, base + "/milestones", Map.of("name", "Design sign-off", "amount", "300000"));
        String design = ms.get(0).get("id").asString();
        postJson(token, base + "/milestones", Map.of("name", "Go-live", "amount", "700000"));
        send(token, "POST", base + "/milestones/" + design + "/invoice", Map.of(), 422);
        send(token, "POST", base + "/milestones/" + design + "/accept", Map.of("note", "Signed by KPA ICT"), 200);
        JsonNode bill = send(token, "POST", base + "/milestones/" + design + "/invoice", Map.of(), 201);
        String designInvoice = bill.get("invoiceId").asString();
        JsonNode inv = getJson(token, "/api/v1/sales/invoices/" + designInvoice);
        assertThat(inv.at("/header/subtotal").decimalValue()).isEqualByComparingTo("300000");
        assertThat(inv.at("/header/total").decimalValue()).isEqualByComparingTo("348000");
        assertThat(inv.at("/header/status").asString()).isEqualTo("DRAFT");
        send(token, "POST", base + "/milestones/" + design + "/invoice", Map.of(), 422);
        send(token, "DELETE", base + "/milestones/" + design, null, 422);
        // Cancelling the draft frees the milestone to be invoiced again.
        send(token, "POST", "/api/v1/sales/invoices/" + designInvoice + "/cancel", null, 200);
        assertThat(getJson(token, base).at("/milestones/0/invoiceId").isNull()).isTrue();
        String again = send(token, "POST", base + "/milestones/" + design + "/invoice", Map.of(), 201).get("invoiceId").asString();
        send(token, "POST", "/api/v1/sales/invoices/" + again + "/post", null, 200);
        assertThat(getJson(token, "/api/v1/projects/" + project).at("/financials/invoiced").decimalValue())
                .isEqualByComparingTo("300000");

        // A monthly retainer bills period after period; the last part month is pro rata.
        postJson(token, base + "/retainers", Map.of("description", "Support and hosting", "amount", "50000",
                "startDate", "2026-01-01", "endDate", "2026-02-14", "includedHours", "10"));
        String retainer = getJson(token, base).at("/retainers/0/id").asString();
        JsonNode jan = send(token, "POST", base + "/retainers/" + retainer + "/invoice", Map.of(), 201);
        assertThat(jan.get("periodStart").asString()).isEqualTo("2026-01-01");
        assertThat(jan.get("periodEnd").asString()).isEqualTo("2026-01-31");
        JsonNode feb = send(token, "POST", base + "/retainers/" + retainer + "/invoice", Map.of(), 201);
        assertThat(feb.get("periodEnd").asString()).isEqualTo("2026-02-14");
        assertThat(feb.get("amount").decimalValue()).isEqualByComparingTo("25000"); // 14 of 28 days
        send(token, "POST", base + "/retainers/" + retainer + "/invoice", Map.of(), 422);

        // Sprints and time: approved, billable hours at charge rates, invoiced once.
        JsonNode sprints = postJson(token, "/api/v1/projects/" + project + "/sprints", Map.of("name", "Sprint 1",
                "goal", "Gate pass API", "startDate", "2026-11-23", "endDate", "2026-12-04", "plannedPoints", 21));
        String sprint = sprints.get(0).get("id").asString();
        String dev = postJson(token, "/api/v1/projects/staff", Map.of("entityId", main, "code", "DEV1",
                "name", "Dev One", "costRate", "1000", "chargeRate", "2500")).get("id").asString();
        String day = LocalDate.now().toString();
        JsonNode hours = postJson(token, "/api/v1/projects/timesheets", Map.of("entityId", main, "staffId", dev,
                "entries", List.of(
                        Map.of("projectId", project, "sprintId", sprint, "workDate", day, "hours", "6"),
                        Map.of("projectId", project, "sprintId", sprint, "workDate", day, "hours", "2", "billable", false))));
        assertThat(hours.get(0).get("sprintName").asString()).isEqualTo("Sprint 1");
        send(token, "POST", base + "/time/invoice", Map.of(), 422); // nothing approved yet
        send(token, "POST", "/api/v1/projects/timesheets/approve", Map.of("ids", List.of(
                hours.get(0).get("id").asString(), hours.get(1).get("id").asString())), 200);
        assertThat(getJson(token, base).at("/unbilledTime/0/amount").decimalValue()).isEqualByComparingTo("15000");
        JsonNode time = send(token, "POST", base + "/time/invoice", Map.of(), 201);
        assertThat(time.get("amount").decimalValue()).isEqualByComparingTo("15000");
        assertThat(getJson(token, base).get("unbilledTime").size()).isZero();
        send(token, "POST", base + "/time/invoice", Map.of(), 422);
        JsonNode sp = getJson(token, "/api/v1/projects/" + project + "/sprints").get(0);
        assertThat(sp.get("hours").decimalValue()).isEqualByComparingTo("8");
        assertThat(sp.get("cost").decimalValue()).isEqualByComparingTo("8000");
        assertThat(getJson(token, base).get("billings").size()).isEqualTo(5);

        // A company project has no one to invoice; viewers cannot raise invoices.
        String internal = postJson(token, "/api/v1/projects", Map.of("entityId", main, "name", "R&D",
                "origin", "INTERNAL")).at("/project/id").asString();
        assertThat(getJson(token, "/api/v1/projects/" + internal + "/billing").get("canBill").asBoolean()).isFalse();
        String viewer = viewerToken(tenant);
        getJson(viewer, base);
        send(viewer, "POST", base + "/time/invoice", Map.of(), 403);
    }
}
