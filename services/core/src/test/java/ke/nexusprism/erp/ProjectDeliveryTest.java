package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class ProjectDeliveryTest extends ApiTestSupport {

    @Test
    void boqRequisitionsTimesheetsAndJobCosting() throws Exception {
        Tenant tenant = provisionTenant("deliver");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        String store = postJson(token, "/api/v1/inventory/warehouses", Map.of("entityId", main, "code", "MAIN",
                "name", "Main store", "kind", "STORE")).get("id").asString();
        String plugs = postJson(token, "/api/v1/inventory/items", Map.of("code", "RJ45", "name", "RJ45 plug"))
                .get("id").asString();
        postJson(token, "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "ADJUSTMENT",
                "warehouseId", store, "accountId", accountId(token, main, "3100"),
                "lines", List.of(Map.of("itemId", plugs, "quantity", "100", "unitCost", "10"))));
        String project = postJson(token, "/api/v1/projects", Map.of("entityId", main, "name", "Office LAN",
                "origin", "INTERNAL")).at("/project/id").asString();

        // The BOQ: materials, labour and a subcontract, each with cost and price.
        JsonNode boq = send(token, "PUT", "/api/v1/projects/" + project + "/boq", Map.of("lines", List.of(
                Map.of("section", "Cabling", "kind", "MATERIAL", "itemId", plugs, "quantity", "80", "unitCost", "10",
                        "unitPrice", "15"),
                Map.of("section", "Cabling", "kind", "LABOUR", "description", "Installation", "unit", "h",
                        "quantity", "40", "unitCost", "500", "unitPrice", "1000"),
                Map.of("kind", "SUBCONTRACT", "description", "Civil works", "quantity", "1", "unitCost", "20000",
                        "unitPrice", "26000"))), 200);
        assertThat(boq.size()).isEqualTo(3);
        assertThat(boq.get(0).get("description").asString()).isEqualTo("RJ45 plug");
        assertThat(boq.get(1).get("costTotal").decimalValue()).isEqualByComparingTo("20000");
        long plugLine = boq.get(0).get("id").asLong();
        long labourLine = boq.get(1).get("id").asLong();

        // A requisition must be approved before the store issues against it, and only what is still open.
        JsonNode req = postJson(token, "/api/v1/projects/requisitions", Map.of("projectId", project,
                "warehouseId", store, "lines", List.of(Map.of("itemId", plugs, "boqLineId", plugLine, "quantity", "50"))));
        String reqId = req.at("/header/id").asString();
        long reqLine = req.at("/lines/0/id").asLong();
        assertThat(req.at("/header/number").asString()).isEqualTo("REQ-000001");
        assertThat(req.at("/header/status").asString()).isEqualTo("SUBMITTED");
        send(token, "POST", "/api/v1/projects/requisitions/" + reqId + "/issue",
                Map.of("lines", List.of(Map.of("lineId", reqLine, "quantity", "30"))), 422);
        send(token, "POST", "/api/v1/projects/requisitions/" + reqId + "/reject", Map.of(), 422);
        send(token, "POST", "/api/v1/projects/requisitions/" + reqId + "/approve", null, 200);
        JsonNode part = send(token, "POST", "/api/v1/projects/requisitions/" + reqId + "/issue",
                Map.of("lines", List.of(Map.of("lineId", reqLine, "quantity", "30"))), 200);
        assertThat(part.at("/header/status").asString()).isEqualTo("PARTLY_ISSUED");
        assertThat(part.at("/issues/0/totalValue").decimalValue()).isEqualByComparingTo("300");
        send(token, "POST", "/api/v1/projects/requisitions/" + reqId + "/issue",
                Map.of("lines", List.of(Map.of("lineId", reqLine, "quantity", "25"))), 422);
        JsonNode done = send(token, "POST", "/api/v1/projects/requisitions/" + reqId + "/issue",
                Map.of("lines", List.of(Map.of("lineId", reqLine, "quantity", "20"))), 200);
        assertThat(done.at("/header/status").asString()).isEqualTo("ISSUED");
        JsonNode issueDoc = getJson(token, "/api/v1/inventory/documents/" + done.at("/issues/0/id").asString());
        assertThat(issueDoc.at("/header/projectId").asString()).isEqualTo(project);
        assertThat(issueDoc.at("/header/reference").asString()).isEqualTo("REQ-000001");

        // A BOQ line with stock issued against it cannot be dropped.
        assertThat(getJson(token, "/api/v1/projects/" + project + "/boq").get(0).get("issued").decimalValue())
                .isEqualByComparingTo("50");
        send(token, "PUT", "/api/v1/projects/" + project + "/boq", Map.of("lines", List.of()), 422);

        // Staff: the admin's own sign-in, and a technician without one.
        String adminUser = getJson(token, "/api/v1/projects/staff/users").get(0).get("id").asString();
        postJson(token, "/api/v1/projects/staff", Map.of("entityId", main, "code", "ME", "name", "Admin",
                "costRate", "400", "chargeRate", "1000", "userId", adminUser));
        String tech = postJson(token, "/api/v1/projects/staff", Map.of("entityId", main, "code", "TECH2",
                "name", "Technician", "costRate", "300")).get("id").asString();
        assertThat(getJson(token, "/api/v1/projects/timesheets/me?entityId=" + main).at("/staff/code").asString())
                .isEqualTo("ME");

        // Hours: one's own, and someone else's as a project manager. No more than 24 a day.
        String today = java.time.LocalDate.now().toString();
        JsonNode mine = postJson(token, "/api/v1/projects/timesheets", Map.of("entityId", main, "entries", List.of(
                Map.of("projectId", project, "boqLineId", labourLine, "workDate", today, "hours", "8",
                        "description", "Patch panel termination"))));
        JsonNode theirs = postJson(token, "/api/v1/projects/timesheets", Map.of("entityId", main, "staffId", tech,
                "entries", List.of(Map.of("projectId", project, "workDate", today, "hours", "6", "billable", false))));
        send(token, "POST", "/api/v1/projects/timesheets", Map.of("entityId", main, "staffId", tech,
                "entries", List.of(Map.of("projectId", project, "workDate", today, "hours", "19"))), 422);
        assertThat(mine.get(0).get("cost").decimalValue()).isEqualByComparingTo("3200");

        // Submitted hours are pending; approved hours are cost.
        JsonNode pending = getJson(token, "/api/v1/projects/" + project + "/costing");
        assertThat(pending.at("/actuals/pendingHours").decimalValue()).isEqualByComparingTo("14");
        assertThat(pending.at("/actuals/labour").decimalValue()).isZero();
        send(token, "POST", "/api/v1/projects/timesheets/reject", Map.of("ids", List.of(theirs.get(0).get("id").asString())), 422);
        send(token, "POST", "/api/v1/projects/timesheets/approve", Map.of("ids", List.of(
                mine.get(0).get("id").asString(), theirs.get(0).get("id").asString())), 200);
        send(token, "DELETE", "/api/v1/projects/timesheets/" + mine.get(0).get("id").asString(), null, 422);

        JsonNode costing = getJson(token, "/api/v1/projects/" + project + "/costing");
        assertThat(costing.at("/actuals/materials").decimalValue()).isEqualByComparingTo("500");
        assertThat(costing.at("/actuals/labour").decimalValue()).isEqualByComparingTo("5000");
        assertThat(costing.at("/actuals/labourHours").decimalValue()).isEqualByComparingTo("14");
        assertThat(costing.at("/actuals/total").decimalValue()).isEqualByComparingTo("5500");
        assertThat(costing.at("/budget/0/kind").asString()).isEqualTo("MATERIAL");
        assertThat(costing.at("/budget/0/cost").decimalValue()).isEqualByComparingTo("800");
        assertThat(costing.at("/materials/0/issued").decimalValue()).isEqualByComparingTo("50");
        assertThat(costing.at("/labour/0/staffName").asString()).isEqualTo("Admin");
        assertThat(costing.at("/labour/0/chargeValue").decimalValue()).isEqualByComparingTo("8000");
        assertThat(getJson(token, "/api/v1/projects/" + project).at("/project/costs").decimalValue())
                .isEqualByComparingTo("5500");

        // Viewers can read the costing but not record hours or raise requisitions.
        String viewer = viewerToken(tenant);
        getJson(viewer, "/api/v1/projects/" + project + "/costing");
        send(viewer, "POST", "/api/v1/projects/timesheets", Map.of("entityId", main, "entries", List.of(
                Map.of("projectId", project, "workDate", today, "hours", "1"))), 403);
        send(viewer, "POST", "/api/v1/projects/requisitions", Map.of("projectId", project, "warehouseId", store,
                "lines", List.of(Map.of("itemId", plugs, "quantity", "1"))), 403);
    }
}
