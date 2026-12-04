package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class EngineeringTest extends ApiTestSupport {

    private static final String E = "/api/v1/engineering";

    private String item(String token, String code) throws Exception {
        return postJson(token, "/api/v1/inventory/items", Map.of("code", code, "name", code + " part")).get("id").asString();
    }

    private String product(String token, UUID entity, String code, String kind, Map<String, Object> extra) throws Exception {
        var body = new java.util.HashMap<String, Object>(extra);
        body.putAll(Map.of("entityId", entity, "code", code, "name", code + " product", "kind", kind));
        return postJson(token, E + "/products", body).at("/product/id").asString();
    }

    private String draftRevision(String token, String productId) throws Exception {
        for (JsonNode r : getJson(token, E + "/products/" + productId).get("revisions")) {
            if (r.get("status").asString().equals("DRAFT")) {
                return r.get("id").asString();
            }
        }
        throw new AssertionError("no draft");
    }

    private static Map<String, Object> itemLine(String itemId, String qty) {
        return Map.of("itemId", itemId, "quantity", qty);
    }

    @Test
    void bomsChangeOrdersAndFirmware() throws Exception {
        Tenant tenant = provisionTenant("eng");
        String admin = loginAdmin(tenant);
        UUID main = entityId(admin, "MAIN");
        String viewer = viewerToken(tenant);

        // Parts in stock at known costs; the enclosure has never been bought.
        String pcb = item(admin, "PCB-1");
        String cell = item(admin, "LOADCELL");
        String screw = item(admin, "SCREW-M3");
        String encl = item(admin, "ENCL-IP67");
        String unit = item(admin, "KOIP-UNIT");
        String store = postJson(admin, "/api/v1/inventory/warehouses", Map.of("entityId", main, "code", "MAIN",
                "name", "Main store", "kind", "STORE")).get("id").asString();
        String supplier = postJson(admin, "/api/v1/purchasing/suppliers", Map.of("code", "S1", "name", "Parts Ltd",
                "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        postJson(admin, "/api/v1/inventory/receipts", Map.of("entityId", main, "supplierId", supplier, "warehouseId", store,
                "lines", List.of(Map.of("itemId", pcb, "quantity", "10", "unitCost", "1500"),
                        Map.of("itemId", cell, "quantity", "8", "unitCost", "12000"),
                        Map.of("itemId", screw, "quantity", "1000", "unitCost", "2"))));

        // Firmware needs its source commit and image checksum before release.
        String fw = product(admin, main, "FW-KOIP", "FIRMWARE", Map.of("repositoryUrl", "https://git.example/koip-fw"));
        String rel = postJson(admin, E + "/firmware", Map.of("productId", fw, "version", "2.4.0")).at("/release/id").asString();
        send(admin, "POST", E + "/firmware/" + rel + "/release", null, 422);
        send(admin, "PUT", E + "/firmware/" + rel, Map.of("gitTag", "v2.4.0", "gitCommit", "A1B2C3D4E5",
                "checksum", "ab".repeat(32), "releaseNotes", "Faster zero tracking"), 200);
        assertThat(send(admin, "POST", E + "/firmware/" + rel + "/release", null, 200).at("/release/status").asString())
                .isEqualTo("RELEASED");
        send(admin, "PUT", E + "/firmware/" + rel, Map.of("gitTag", "v2.4.0-x"), 422);

        // A controller board: PCB, four screws and the firmware, pinned to 2.4.0.
        String board = product(admin, main, "CTRL-BOARD", "HARDWARE", Map.of());
        String boardA = draftRevision(admin, board);
        JsonNode rev = send(admin, "PUT", E + "/products/revisions/" + boardA + "/lines", Map.of("lines", List.of(
                itemLine(pcb, "1"), Map.of("itemId", screw, "quantity", "4", "reference", "J1-J4"),
                Map.of("componentProductId", fw, "firmwareReleaseId", rel, "quantity", "1"))), 200);
        assertThat(rev.get("unitCost").decimalValue()).isEqualByComparingTo("1508");
        assertThat(rev.get("costComplete").asBoolean()).isTrue();
        send(admin, "POST", E + "/products/revisions/" + boardA + "/release", null, 200);

        // The finished system uses the board: a two-level BOM, costed and exploded.
        String system = product(admin, main, "KOIP-WL", "SYSTEM", Map.of("itemId", unit));
        String sysA = draftRevision(admin, system);
        send(admin, "PUT", E + "/products/revisions/" + sysA + "/lines", Map.of("lines", List.of(
                Map.of("componentProductId", board, "quantity", "1"), itemLine(cell, "4"), itemLine(screw, "12"))), 200);
        send(admin, "POST", E + "/products/revisions/" + sysA + "/release", null, 200);
        JsonNode x = getJson(admin, E + "/products/revisions/" + sysA + "/explode?quantity=3");
        assertThat(x.get("unitCost").decimalValue()).isEqualByComparingTo("49532");
        assertThat(x.get("nodes").size()).isEqualTo(6);
        for (JsonNode n : x.get("needs")) {
            if (n.get("code").asString().equals("LOADCELL")) {
                assertThat(n.get("required").decimalValue()).isEqualByComparingTo("12");
                assertThat(n.get("shortage").decimalValue()).isEqualByComparingTo("4");
            }
            if (n.get("code").asString().equals("SCREW-M3")) {
                assertThat(n.get("perUnit").decimalValue()).isEqualByComparingTo("16");
            }
        }

        // A product cannot end up inside itself, and later revisions go through a change order.
        JsonNode boardB = postJson(admin, E + "/products/" + board + "/revisions", Map.of());
        String boardBId = boardB.at("/revision/id").asString();
        assertThat(boardB.at("/revision/revision").asString()).isEqualTo("B");
        assertThat(boardB.get("lines").size()).isEqualTo(3);
        JsonNode cycle = send(admin, "PUT", E + "/products/revisions/" + boardBId + "/lines", Map.of("lines", List.of(
                Map.of("componentProductId", system, "quantity", "1"))), 422);
        assertThat(cycle.get("detail").asString()).contains("already contains");
        send(admin, "POST", E + "/products/revisions/" + boardBId + "/release", null, 422);
        send(admin, "DELETE", E + "/products/revisions/" + boardBId, null, 204);

        // An engineer raises a change; they cannot approve it, and the admin cannot approve their own.
        String engEmail = "eng@" + tenant.slug() + ".test";
        postJson(admin, "/api/v1/users", Map.of("email", engEmail, "fullName", "Wanjiku Engineer",
                "password", "engineer-pass-1", "roles", List.of("ENGINEER")));
        String engineer = login(tenant.slug(), engEmail, "engineer-pass-1");
        JsonNode eco = postJson(engineer, E + "/changes", Map.of("productId", board, "title", "Stronger mounting",
                "reason", "Boards crack on vibrating loaders", "disposition", "REWORK_STOCK"));
        String ecoId = eco.at("/change/id").asString();
        assertThat(eco.at("/change/number").asString()).isEqualTo("ECO-000001");
        assertThat(eco.at("/change/fromRevision").asString()).isEqualTo("A");
        assertThat(eco.at("/change/toRevision").asString()).isEqualTo("B");
        send(engineer, "POST", E + "/changes/" + ecoId + "/submit", null, 422); // nothing changed yet
        String toRev = eco.at("/change/toRevisionId").asString();
        send(engineer, "PUT", E + "/products/revisions/" + toRev + "/lines", Map.of("lines", List.of(
                itemLine(pcb, "1"), Map.of("itemId", screw, "quantity", "6", "reference", "J1-J6"),
                Map.of("componentProductId", fw, "firmwareReleaseId", rel, "quantity", "1"), itemLine(encl, "1"))), 200);
        JsonNode impact = send(engineer, "POST", E + "/changes/" + ecoId + "/submit", null, 200).get("impact");
        assertThat(impact.get("lines").size()).isEqualTo(2);
        assertThat(impact.get("unitCostBefore").decimalValue()).isEqualByComparingTo("1508");
        assertThat(impact.get("costComplete").asBoolean()).isFalse(); // the enclosure has no cost yet
        assertThat(impact.get("usedIn").get(0).get("code").asString()).isEqualTo("KOIP-WL");
        // Under review, the revision is locked.
        send(engineer, "PUT", E + "/products/revisions/" + toRev + "/lines", Map.of("lines", List.of(itemLine(pcb, "1"))), 422);
        send(engineer, "POST", E + "/changes/" + ecoId + "/approve", null, 403);
        send(admin, "POST", E + "/changes/" + ecoId + "/reject", Map.of(), 422); // a reason is needed
        assertThat(send(admin, "POST", E + "/changes/" + ecoId + "/approve", Map.of("note", "Go"), 200)
                .at("/change/status").asString()).isEqualTo("APPROVED");
        send(engineer, "POST", E + "/changes/" + ecoId + "/implement", null, 200);
        JsonNode detail = getJson(admin, E + "/products/" + board);
        assertThat(detail.at("/product/releasedRevision").asString()).isEqualTo("B");
        assertThat(detail.get("revisions").size()).isEqualTo(2);

        // Own changes need someone else's approval.
        JsonNode own = postJson(admin, E + "/changes", Map.of("productId", system, "title", "Six load cells",
                "reason", "Longer bucket", "disposition", "RETROFIT_FIELD"));
        String ownId = own.at("/change/id").asString();
        assertThat(own.get("canDecide").asBoolean()).isFalse();
        send(admin, "PUT", E + "/products/revisions/" + own.at("/change/toRevisionId").asString() + "/lines",
                Map.of("lines", List.of(Map.of("componentProductId", board, "quantity", "1"), itemLine(cell, "6"),
                        itemLine(screw, "12"))), 200);
        send(admin, "POST", E + "/changes/" + ownId + "/submit", null, 200);
        send(admin, "POST", E + "/changes/" + ownId + "/approve", null, 403);

        // Units already at customers show up in the impact of a field retrofit.
        String customer = postJson(admin, "/api/v1/sales/customers", Map.of("code", "QUARRY", "name", "Quarry Ltd",
                "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        postJson(admin, "/api/v1/service/assets", Map.of("entityId", main, "customerId", customer, "name", "Loader 1 scale",
                "itemId", unit));
        JsonNode ownImpact = getJson(admin, E + "/changes/" + ownId).get("impact");
        assertThat(ownImpact.get("installedUnits").asInt()).isEqualTo(1);
        assertThat(ownImpact.get("warnings").toString()).contains("retrofit");

        // Withdrawing firmware flags every BOM that pins it.
        send(admin, "POST", E + "/firmware/" + rel + "/withdraw", Map.of(), 400);
        JsonNode w = send(admin, "POST", E + "/firmware/" + rel + "/withdraw", Map.of("reason", "Drift on cold starts"), 200);
        assertThat(w.get("pinnedIn").size()).isGreaterThanOrEqualTo(1);
        assertThat(getJson(admin, E + "/products/revisions/" + sysA + "/explode").get("warnings").toString())
                .contains("withdrawn");

        // Viewers can look but not change.
        assertThat(getJson(viewer, E + "/products?entityId=" + main).size()).isEqualTo(3);
        send(viewer, "POST", E + "/products", Map.of("entityId", main, "code", "NOPE", "name", "No"), 403);
    }
}
