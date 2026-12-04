package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class HelpdeskTest extends ApiTestSupport {

    @Test
    void ticketsAreTimedAgainstTheContract() throws Exception {
        Tenant tenant = provisionTenant("desk");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        String customer = postJson(token, "/api/v1/sales/customers", Map.of("code", "KPA", "name", "Ports",
                "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        String other = postJson(token, "/api/v1/sales/customers", Map.of("code", "OTHER", "name", "Other",
                "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        String asset = postJson(token, "/api/v1/service/assets", Map.of("entityId", main, "customerId", customer,
                "name", "Rail weighbridge", "category", "WEIGHING", "site", "Kipevu")).at("/asset/id").asString();
        String otherAsset = postJson(token, "/api/v1/service/assets", Map.of("entityId", main, "customerId", other,
                "name", "Other scale")).at("/asset/id").asString();
        String contract = postJson(token, "/api/v1/service/contracts", Map.of("entityId", main, "customerId", customer,
                "title", "24/7 support", "kind", "SUPPORT", "startDate", "2026-01-01", "amount", "50000",
                "coverage", "ALWAYS", "assetIds", List.of(asset))).at("/contract/id").asString();
        String adminUser = getJson(token, "/api/v1/projects/staff/users").get(0).get("id").asString();
        String me = postJson(token, "/api/v1/projects/staff", Map.of("entityId", main, "code", "ME", "name", "Admin Tech",
                "costRate", "400", "userId", adminUser)).get("id").asString();
        assertThat(getJson(token, "/api/v1/service/tickets/assignees?entityId=" + main).size()).isEqualTo(1);

        // A critical fault logged three hours ago: the contract is found from the asset, 24/7, 2 h to respond.
        OffsetDateTime opened = OffsetDateTime.now().minusHours(3).withNano(0);
        JsonNode t = postJson(token, "/api/v1/service/tickets", Map.of("entityId", main, "customerId", customer,
                "assetId", asset, "subject", "Weighbridge reading zero", "priority", "CRITICAL", "channel", "PHONE",
                "reportedBy", "Station master", "openedAt", opened.toString())).get("ticket");
        String id = t.get("id").asString();
        String path = "/api/v1/service/tickets/" + id;
        assertThat(t.get("number").asString()).isEqualTo("TKT-000001");
        assertThat(t.get("contractId").asString()).isEqualTo(contract);
        assertThat(t.get("coverage").asString()).isEqualTo("ALWAYS");
        assertThat(OffsetDateTime.parse(t.get("responseDueAt").asString()).toInstant())
                .isEqualTo(opened.plusHours(2).toInstant());
        assertThat(OffsetDateTime.parse(t.get("resolveDueAt").asString()).toInstant())
                .isEqualTo(opened.plusHours(8).toInstant());
        assertThat(t.get("responseBreached").asBoolean()).isTrue();
        assertThat(t.get("chargeable").asBoolean()).isFalse();
        assertThat(getJson(token, "/api/v1/service/tickets?entityId=" + main + "&view=BREACHED").size()).isEqualTo(1);

        // Nothing to say is refused; the first note is the (late) response.
        send(token, "POST", path + "/updates", Map.of(), 422);
        JsonNode d = send(token, "POST", path + "/updates", Map.of("note", "Technician on the way", "status",
                "IN_PROGRESS", "assignedTo", me), 200);
        assertThat(d.at("/ticket/firstResponseAt").isNull()).isFalse();
        assertThat(d.at("/ticket/assignedToName").asString()).isEqualTo("Admin Tech");
        assertThat(getJson(token, "/api/v1/service/tickets?entityId=" + main + "&view=MINE").size()).isEqualTo(1);

        // Waiting on the customer stops the resolution clock.
        String due = d.at("/ticket/resolveDueAt").asString();
        send(token, "POST", path + "/updates", Map.of("note", "Waiting for site access", "status", "WAITING"), 200);
        d = send(token, "POST", path + "/updates", Map.of("status", "IN_PROGRESS", "hours", "1.5"), 200);
        assertThat(OffsetDateTime.parse(d.at("/ticket/resolveDueAt").asString()))
                .isAfterOrEqualTo(OffsetDateTime.parse(due));
        assertThat(d.at("/ticket/hoursSpent").decimalValue()).isEqualByComparingTo("1.5");

        // Resolving needs a resolution; closed tickets can be reopened but not cancelled.
        send(token, "POST", path + "/updates", Map.of("status", "RESOLVED"), 422);
        d = send(token, "POST", path + "/updates", Map.of("status", "RESOLVED", "note", "Replaced load cell 3"), 200);
        assertThat(d.at("/ticket/resolution").asString()).isEqualTo("Replaced load cell 3");
        assertThat(d.at("/ticket/resolveBreached").asBoolean()).isFalse();
        send(token, "POST", path + "/updates", Map.of("status", "CLOSED"), 200);
        send(token, "POST", path + "/updates", Map.of("status", "CANCELLED"), 422);
        d = send(token, "POST", path + "/updates", Map.of("status", "IN_PROGRESS", "note", "Fault came back"), 200);
        assertThat(d.at("/ticket/resolvedAt").isNull()).isTrue();
        assertThat(d.get("updates").size()).isEqualTo(6);

        // No asset or contract: default targets in business hours, and the work is chargeable.
        Map<String, Object> req = new HashMap<>(Map.of("entityId", main, "customerId", customer,
                "subject", "Add a user to the portal", "kind", "REQUEST", "priority", "LOW"));
        JsonNode t2 = postJson(token, "/api/v1/service/tickets", req).get("ticket");
        assertThat(t2.get("coverage").asString()).isEqualTo("BUSINESS");
        assertThat(t2.get("responseHours").asInt()).isEqualTo(24);
        assertThat(t2.get("chargeable").asBoolean()).isTrue();

        // Raising the priority and naming the asset brings the contract's targets in.
        req.put("priority", "CRITICAL");
        req.put("assetId", asset);
        JsonNode e = send(token, "PUT", "/api/v1/service/tickets/" + t2.get("id").asString(), req, 200).get("ticket");
        assertThat(e.get("contractId").asString()).isEqualTo(contract);
        assertThat(e.get("coverage").asString()).isEqualTo("ALWAYS");
        assertThat(e.get("responseHours").asInt()).isEqualTo(2);

        // Another customer's asset is refused.
        req.put("assetId", otherAsset);
        send(token, "POST", "/api/v1/service/tickets", req, 422);

        JsonNode summary = getJson(token, "/api/v1/service/tickets/summary?entityId=" + main);
        assertThat(summary.get("open").asInt()).isEqualTo(2);
        assertThat(summary.at("/openByPriority/0/count").asInt()).isEqualTo(2);

        // With tickets on them, the asset and contract keep their history.
        send(token, "DELETE", "/api/v1/service/contracts/" + contract, null, 422);

        String viewer = viewerToken(tenant);
        getJson(viewer, "/api/v1/service/tickets?entityId=" + main);
        getJson(viewer, path);
        send(viewer, "POST", path + "/updates", Map.of("note", "x"), 403);
    }
}
