package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class InventoryTest extends ApiTestSupport {

    private BigDecimal balance(String token, UUID entity, String code) throws Exception {
        for (JsonNode r : getJson(token, "/api/v1/accounting/reports/trial-balance?entityId=" + entity).get("rows")) {
            if (r.get("code").asString().equals(code)) {
                return r.get("debit").decimalValue().subtract(r.get("credit").decimalValue());
            }
        }
        return BigDecimal.ZERO;
    }

    private String item(String token, String code, String tracking) throws Exception {
        return postJson(token, "/api/v1/inventory/items", Map.of("code", code, "name", code + " item",
                "tracking", tracking)).get("id").asString();
    }

    private String warehouse(String token, UUID entity, String code, String kind) throws Exception {
        return postJson(token, "/api/v1/inventory/warehouses", Map.of("entityId", entity, "code", code,
                "name", code, "kind", kind)).get("id").asString();
    }

    private JsonNode stockOf(String token, UUID entity, String itemId, String warehouseId) throws Exception {
        JsonNode rows = getJson(token, "/api/v1/inventory/stock?entityId=" + entity + "&itemId=" + itemId
                + "&warehouseId=" + warehouseId);
        return rows.size() == 0 ? null : rows.get(0);
    }

    @Test
    void orderedStockIsReceivedBilledIssuedAndReturned() throws Exception {
        Tenant tenant = provisionTenant("stock");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        String store = warehouse(token, main, "MAIN", "STORE");
        String van = warehouse(token, main, "VAN-1", "VAN");
        String cable = item(token, "CAT6A-UTP", "REEL");
        String sw = item(token, "SW-24P", "SERIAL");
        String plugs = item(token, "RJ45-6A", "NONE");
        String supplier = postJson(token, "/api/v1/purchasing/suppliers", Map.of("code", "MULTI", "name",
                "Multi-Cable", "currency", "KES", "paymentTermsDays", 30)).get("id").asString();

        // An approved order for two reels of cable, two switches and plugs.
        String po = postJson(token, "/api/v1/purchasing/orders", Map.of("entityId", main, "supplierId", supplier,
                "lines", List.of(
                        Map.of("itemCode", "cat6a-utp", "description", "Cat6A cable", "quantity", "610", "unitPrice", "50", "taxCode", "B"),
                        Map.of("itemCode", "SW-24P", "description", "24 port switch", "quantity", "2", "unitPrice", "40000", "taxCode", "B"),
                        Map.of("itemCode", "RJ45-6A", "description", "Plugs", "quantity", "100", "unitPrice", "60", "taxCode", "B"))))
                .at("/header/id").asString();
        send(token, "POST", "/api/v1/purchasing/orders/" + po + "/approve", null, 200);
        JsonNode lines = getJson(token, "/api/v1/inventory/orders/" + po + "/lines");
        assertThat(lines.get(0).get("itemId").asString()).isEqualTo(cable);
        long cableLine = lines.get(0).get("id").asLong();
        long switchLine = lines.get(1).get("id").asLong();
        long plugLine = lines.get(2).get("id").asLong();

        // Serial counts and reel lengths must add up; more than ordered is refused.
        send(token, "POST", "/api/v1/inventory/receipts", Map.of("entityId", main, "purchaseOrderId", po,
                "warehouseId", store, "lines", List.of(Map.of("purchaseOrderLineId", switchLine, "quantity", "2",
                        "serials", List.of(Map.of("serial", "SN1"))))), 422);
        send(token, "POST", "/api/v1/inventory/receipts", Map.of("entityId", main, "purchaseOrderId", po,
                "warehouseId", store, "lines", List.of(Map.of("purchaseOrderLineId", plugLine, "quantity", "101"))), 422);

        JsonNode grn = postJson(token, "/api/v1/inventory/receipts", Map.of("entityId", main, "purchaseOrderId", po,
                "warehouseId", store, "deliveryNote", "DN-55", "lines", List.of(
                        Map.of("purchaseOrderLineId", cableLine, "quantity", "610", "reels", List.of(
                                Map.of("reelNumber", "R-001", "length", "305"), Map.of("reelNumber", "R-002", "length", "305"))),
                        Map.of("purchaseOrderLineId", switchLine, "quantity", "2", "serials", List.of(
                                Map.of("serial", "SN1", "macAddress", "00:1A:2B:3C:4D:01"), Map.of("serial", "SN2"))),
                        Map.of("purchaseOrderLineId", plugLine, "quantity", "100"))));
        assertThat(grn.at("/header/number").asString()).isEqualTo("GRN-000001");
        assertThat(grn.at("/header/totalValue").decimalValue()).isEqualByComparingTo("116500");
        assertThat(balance(token, main, "1300")).isEqualByComparingTo("116500");
        assertThat(balance(token, main, "2310")).isEqualByComparingTo("-116500");
        assertThat(getJson(token, "/api/v1/inventory/reports/received-not-billed?entityId=" + main).get(0)
                .get("balance").decimalValue()).isEqualByComparingTo("116500");

        // The bill clears "received not billed" instead of going to an expense.
        String bill = send(token, "POST", "/api/v1/purchasing/orders/" + po + "/bill",
                Map.of("supplierInvoiceNumber", "MC-901"), 201).at("/header/id").asString();
        send(token, "POST", "/api/v1/purchasing/bills/" + bill + "/post", null, 200);
        assertThat(balance(token, main, "2310")).isZero();
        assertThat(balance(token, main, "6800")).isZero();
        assertThat(getJson(token, "/api/v1/inventory/reports/received-not-billed?entityId=" + main).size()).isZero();

        // A switch and a reel go into the van.
        send(token, "POST", "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "TRANSFER",
                "warehouseId", store, "toWarehouseId", van, "lines", List.of(
                        Map.of("itemId", sw, "quantity", "1", "serials", List.of("sn1")))), 201);
        String reel1 = getJson(token, "/api/v1/inventory/reels?entityId=" + main).get(0).get("id").asString();
        send(token, "POST", "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "TRANSFER",
                "warehouseId", store, "toWarehouseId", van, "lines", List.of(
                        Map.of("itemId", cable, "quantity", "100", "reelId", reel1))), 422); // reels move whole
        send(token, "POST", "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "TRANSFER",
                "warehouseId", store, "toWarehouseId", van, "lines", List.of(
                        Map.of("itemId", cable, "quantity", "305", "reelId", reel1))), 201);
        assertThat(stockOf(token, main, sw, van).get("quantity").decimalValue()).isEqualByComparingTo("1");
        assertThat(balance(token, main, "1300")).isEqualByComparingTo("116500");

        // Issue to a project from the van: the switch and 120 m off the reel.
        String project = postJson(token, "/api/v1/projects", Map.of("entityId", main, "name", "Office LAN",
                "origin", "INTERNAL")).at("/project/id").asString();
        JsonNode issue = postJson(token, "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "ISSUE",
                "warehouseId", van, "projectId", project, "lines", List.of(
                        Map.of("itemId", sw, "quantity", "1", "serials", List.of("SN1")),
                        Map.of("itemId", cable, "quantity", "120", "reelId", reel1))));
        assertThat(issue.at("/header/number").asString()).isEqualTo("ISS-000001");
        assertThat(issue.at("/header/totalValue").decimalValue()).isEqualByComparingTo("46000");
        assertThat(balance(token, main, "5000")).isEqualByComparingTo("46000");
        assertThat(balance(token, main, "1300")).isEqualByComparingTo("70500");
        JsonNode serial = getJson(token, "/api/v1/inventory/serials?entityId=" + main + "&q=4D:01").get(0);
        assertThat(serial.get("status").asString()).isEqualTo("ISSUED");
        assertThat(serial.get("projectId").asString()).isEqualTo(project);
        assertThat(getJson(token, "/api/v1/inventory/reels?entityId=" + main).get(0).get("remaining").decimalValue())
                .isEqualByComparingTo("185");
        // The same serial cannot go out twice.
        send(token, "POST", "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "ISSUE",
                "warehouseId", van, "lines", List.of(Map.of("itemId", sw, "quantity", "1", "serials", List.of("SN1")))), 422);

        // 20 m comes back on the reel, at what the project was charged.
        postJson(token, "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "RETURN",
                "warehouseId", van, "projectId", project, "lines", List.of(
                        Map.of("itemId", cable, "quantity", "20", "reelId", reel1))));
        assertThat(getJson(token, "/api/v1/inventory/reels?entityId=" + main).get(0).get("remaining").decimalValue())
                .isEqualByComparingTo("205");
        assertThat(balance(token, main, "5000")).isEqualByComparingTo("45000");
        send(token, "POST", "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "RETURN",
                "warehouseId", van, "projectId", project, "lines", List.of(
                        Map.of("itemId", cable, "quantity", "101", "reelId", reel1))), 422);

        // The movement history follows the serial.
        JsonNode history = getJson(token, "/api/v1/inventory/moves?entityId=" + main + "&serialId=" + serial.get("id").asString());
        assertThat(history.size()).isEqualTo(4); // received, out of store, into van, issued

        // Stock value agrees with the ledger.
        BigDecimal stockValue = BigDecimal.ZERO;
        for (JsonNode r : getJson(token, "/api/v1/inventory/stock?entityId=" + main)) {
            stockValue = stockValue.add(r.get("value").decimalValue());
        }
        assertThat(stockValue).isEqualByComparingTo(balance(token, main, "1300"));
    }

    @Test
    void averageCostAdjustmentsAndPermissions() throws Exception {
        Tenant tenant = provisionTenant("avg");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        String store = warehouse(token, main, "MAIN", "STORE");
        String plugs = item(token, "RJ45", "NONE");

        // Opening stock against retained earnings, then a second lot at a higher cost.
        postJson(token, "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "ADJUSTMENT",
                "warehouseId", store, "accountId", accountId(token, main, "3100"), "reference", "Opening stock",
                "lines", List.of(Map.of("itemId", plugs, "quantity", "10", "unitCost", "100"))));
        String supplier = postJson(token, "/api/v1/purchasing/suppliers", Map.of("code", "S1", "name", "S1",
                "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        postJson(token, "/api/v1/inventory/receipts", Map.of("entityId", main, "supplierId", supplier,
                "warehouseId", store, "lines", List.of(Map.of("itemId", plugs, "quantity", "10", "unitCost", "130"))));
        assertThat(stockOf(token, main, plugs, store).get("averageCost").decimalValue()).isEqualByComparingTo("115");

        // Out at the average; the last of it leaves at exactly what is left.
        JsonNode out = postJson(token, "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "ISSUE",
                "warehouseId", store, "accountId", accountId(token, main, "6800"),
                "lines", List.of(Map.of("itemId", plugs, "quantity", "5"))));
        assertThat(out.at("/header/totalValue").decimalValue()).isEqualByComparingTo("575");
        assertThat(balance(token, main, "6800")).isEqualByComparingTo("575");
        send(token, "POST", "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "ISSUE",
                "warehouseId", store, "lines", List.of(Map.of("itemId", plugs, "quantity", "16"))), 422);

        // A count finds one missing: written off to stock adjustments.
        postJson(token, "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "ADJUSTMENT",
                "warehouseId", store, "lines", List.of(Map.of("itemId", plugs, "quantity", "-1"))));
        assertThat(balance(token, main, "5030")).isEqualByComparingTo("115");
        assertThat(stockOf(token, main, plugs, store).get("quantity").decimalValue()).isEqualByComparingTo("14");
        assertThat(balance(token, main, "1300")).isEqualByComparingTo("1610");

        // A service item is not stock; viewers read but cannot move stock.
        String labour = postJson(token, "/api/v1/inventory/items", Map.of("code", "LABOUR", "name", "Labour",
                "kind", "SERVICE")).get("id").asString();
        send(token, "POST", "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "ADJUSTMENT",
                "warehouseId", store, "lines", List.of(Map.of("itemId", labour, "quantity", "1", "unitCost", "1"))), 422);
        String viewer = viewerToken(tenant);
        getJson(viewer, "/api/v1/inventory/stock?entityId=" + main);
        send(viewer, "POST", "/api/v1/inventory/documents", Map.of("entityId", main, "kind", "ADJUSTMENT",
                "warehouseId", store, "lines", List.of(Map.of("itemId", plugs, "quantity", "1", "unitCost", "1"))), 403);
        send(viewer, "POST", "/api/v1/inventory/items", Map.of("code", "X1", "name", "X"), 403);
    }
}
