package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class MaintenanceAndReturnsTest extends ApiTestSupport {

    @Test
    void plansVisitsCalibrationAndReturns() throws Exception {
        Tenant tenant = provisionTenant("pm");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        LocalDate today = LocalDate.now();
        String customer = postJson(token, "/api/v1/sales/customers", Map.of("code", "SUGAR", "name", "Sugar Co",
                "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        String scale = postJson(token, "/api/v1/service/assets", Map.of("entityId", main, "customerId", customer,
                "name", "Cane weighbridge", "category", "WEIGHING", "serial", "WB-1",
                "warrantyUntil", today.plusMonths(6).toString())).at("/asset/id").asString();
        String ups = postJson(token, "/api/v1/service/assets", Map.of("entityId", main, "customerId", customer,
                "name", "UPS 10 kVA", "category", "POWER")).at("/asset/id").asString();
        String contract = postJson(token, "/api/v1/service/contracts", Map.of("entityId", main, "customerId", customer,
                "title", "Factory AMC", "startDate", today.minusMonths(4).toString(), "amount", "90000",
                "pmVisitsPerYear", 0, "assetIds", List.of(scale, ups))).at("/contract/id").asString();
        String m = "/api/v1/service/maintenance";

        // A contract with no visits a year cannot make plans; with four it plans every three months.
        send(token, "POST", m + "/plans/from-contract", Map.of("contractId", contract), 422);
        Map<String, Object> terms = new HashMap<>(Map.of("entityId", main, "customerId", customer, "title", "Factory AMC",
                "startDate", today.minusMonths(4).toString(), "amount", "90000", "pmVisitsPerYear", 4));
        send(token, "PUT", "/api/v1/service/contracts/" + contract, terms, 200);
        JsonNode made = postJson(token, m + "/plans/from-contract", Map.of("contractId", contract,
                "checklist", "Clean\nCheck cables"));
        assertThat(made.get("added").asInt()).isEqualTo(2);
        assertThat(made.at("/plans/0/intervalMonths").asInt()).isEqualTo(3);
        assertThat(made.at("/plans/0/nextDue").asString()).isEqualTo(today.minusMonths(1).toString());
        assertThat(made.at("/plans/0/overdue").asBoolean()).isTrue();
        assertThat(postJson(token, m + "/plans/from-contract", Map.of("contractId", contract)).get("alreadyPlanned")
                .asInt()).isEqualTo(2);

        // A yearly Weights and Measures verification on the weighbridge, due in 20 days.
        JsonNode wm = postJson(token, m + "/plans", Map.of("entityId", main, "assetId", scale, "kind", "VERIFICATION",
                "title", "W&M verification", "intervalMonths", 12, "nextDue", today.plusDays(20).toString()));
        send(token, "POST", m + "/plans", Map.of("entityId", main, "assetId", scale, "title", "x",
                "intervalMonths", 0, "nextDue", today.toString()), 422);
        JsonNode summary = getJson(token, m + "/summary?entityId=" + main);
        assertThat(summary.at("/overdueByKind/0/count").asInt()).isEqualTo(2);
        assertThat(summary.get("dueNext30Days").asInt()).isEqualTo(1);

        // Booking everything due in the next 30 days makes three visits, once.
        JsonNode booked = send(token, "POST", m + "/schedule-due", Map.of("entityId", main), 200);
        assertThat(booked.size()).isEqualTo(3);
        assertThat(booked.get(0).get("number").asString()).startsWith("MV-");
        assertThat(booked.get(0).get("contractNumber").asString()).isEqualTo("SC-000001");
        assertThat(send(token, "POST", m + "/schedule-due", Map.of("entityId", main), 200).size()).isZero();
        send(token, "POST", m + "/plans/" + wm.get("id").asString() + "/schedule", Map.of(), 422);

        // Verification needs the certificate number; doing it moves the plan on a year from that day.
        JsonNode visits = getJson(token, m + "/visits?entityId=" + main + "&status=SCHEDULED");
        String wmVisit = null;
        String pmVisit = null;
        for (JsonNode v : visits) {
            if (v.get("kind").asString().equals("VERIFICATION")) {
                wmVisit = v.get("id").asString();
            } else if (v.get("assetId").asString().equals(ups)) {
                pmVisit = v.get("id").asString();
            }
        }
        send(token, "POST", m + "/visits/" + wmVisit + "/complete", Map.of("result", "PASS"), 422);
        JsonNode done = send(token, "POST", m + "/visits/" + wmVisit + "/complete", Map.of("result", "PASS",
                "certificateRef", "WM/2026/00123", "findings", "Within tolerance at 10, 30 and 60 t", "hours", "3"), 200);
        assertThat(done.get("status").asString()).isEqualTo("DONE");
        JsonNode plan = getJson(token, m + "/plans?entityId=" + main + "&assetId=" + scale + "&kind=VERIFICATION").get(0);
        assertThat(plan.get("lastDone").asString()).isEqualTo(today.toString());
        assertThat(plan.get("nextDue").asString()).isEqualTo(today.plusYears(1).toString());
        assertThat(plan.get("openVisitId").isNull()).isTrue();
        send(token, "POST", m + "/visits/" + wmVisit + "/complete", Map.of("result", "PASS"), 422);

        // A failed preventive visit is recorded; the plan still moves on.
        send(token, "POST", m + "/visits/" + pmVisit + "/complete", Map.of("result", "FAIL",
                "findings", "Battery string 2 swollen"), 200);
        assertThat(getJson(token, m + "/summary?entityId=" + main).get("failedLast90Days").asInt()).isEqualTo(1);

        // Return: the UPS goes back to the supplier and comes back as a replacement.
        String supplier = postJson(token, "/api/v1/purchasing/suppliers", Map.of("code", "APC", "name", "APC Ltd",
                "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        JsonNode ret = postJson(token, "/api/v1/service/returns", Map.of("entityId", main, "customerId", customer,
                "assetId", ups, "fault", "Battery string 2 swollen", "serial", "UPS-OLD-1")).get("ret");
        String r = "/api/v1/service/returns/" + ret.get("id").asString();
        assertThat(ret.get("number").asString()).isEqualTo("RMA-000001");
        assertThat(ret.get("item").asString()).isEqualTo("UPS 10 kVA");
        assertThat(getJson(token, "/api/v1/service/assets/" + ups).at("/asset/status").asString()).isEqualTo("UNDER_REPAIR");
        send(token, "POST", r + "/status", Map.of("status", "AT_SUPPLIER"), 422);
        send(token, "POST", r + "/status", Map.of("status", "RETURNED"), 422);
        send(token, "POST", r + "/status", Map.of("status", "AT_SUPPLIER", "supplierId", supplier,
                "supplierRef", "APC-RMA-778", "waybill", "G4S 123"), 200);
        send(token, "POST", r + "/status", Map.of("status", "REPLACED"), 422);
        send(token, "POST", r + "/status", Map.of("status", "REPLACED", "replacementSerial", "UPS-NEW-9"), 200);
        JsonNode back = send(token, "POST", r + "/status", Map.of("status", "RETURNED", "note", "Installed on site"), 200);
        assertThat(back.at("/ret/returnedOn").asString()).isEqualTo(today.toString());
        assertThat(back.get("events").size()).isEqualTo(4);
        JsonNode upsNow = getJson(token, "/api/v1/service/assets/" + ups).get("asset");
        assertThat(upsNow.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(upsNow.get("serial").asString()).isEqualTo("UPS-NEW-9");
        assertThat(upsNow.get("notes").asString()).contains("RMA-000001");
        assertThat(getJson(token, "/api/v1/service/returns?entityId=" + main).size()).isZero();
        assertThat(getJson(token, "/api/v1/service/returns?entityId=" + main + "&view=ALL").size()).isEqualTo(1);

        // The weighbridge is under warranty, so its return is flagged.
        JsonNode wr = postJson(token, "/api/v1/service/returns", Map.of("entityId", main, "customerId", customer,
                "assetId", scale, "fault", "Load cell drift")).get("ret");
        assertThat(wr.get("underWarranty").asBoolean()).isTrue();

        // Assets with maintenance or returns keep their history.
        send(token, "DELETE", "/api/v1/service/assets/" + ups, null, 422);

        String viewer = viewerToken(tenant);
        getJson(viewer, m + "/plans?entityId=" + main);
        getJson(viewer, "/api/v1/service/returns?entityId=" + main);
        send(viewer, "POST", m + "/schedule-due", Map.of("entityId", main), 403);
    }
}
