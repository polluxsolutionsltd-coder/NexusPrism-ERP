package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class PurchasingTest extends ApiTestSupport {

    private UUID supplier(String token, String code, String currency) throws Exception {
        return UUID.fromString(postJson(token, "/api/v1/purchasing/suppliers", Map.of(
                "code", code, "name", code + " Ltd", "kraPin", "P051234567X", "currency", currency,
                "paymentTermsDays", 30, "bankDetails", "KCB Kiserian 1234567890")).get("id").asString());
    }

    private static Map<String, Object> line(String description, String qty, String price, String tax) {
        return Map.of("description", description, "quantity", qty, "unitPrice", price, "taxCode", tax);
    }

    private BigDecimal balance(String token, UUID entity, String code) throws Exception {
        for (JsonNode r : getJson(token, "/api/v1/accounting/reports/trial-balance?entityId=" + entity).get("rows")) {
            if (r.get("code").asString().equals(code)) {
                return r.get("debit").decimalValue().subtract(r.get("credit").decimalValue());
            }
        }
        return BigDecimal.ZERO;
    }

    @Test
    void orderIsApprovedBilledAndPaidWithWithholding() throws Exception {
        Tenant tenant = provisionTenant("buy");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID cables = supplier(token, "CABLES", "KES");
        UUID subcontract = accountId(token, main, "5010");

        JsonNode po = postJson(token, "/api/v1/purchasing/orders", Map.of(
                "entityId", main, "supplierId", cables, "reference", "Project KR terminus",
                "lines", List.of(Map.of("description", "Cat6A cable, 305 m boxes", "quantity", "40",
                        "unitPrice", "25000", "taxCode", "B", "accountId", accountId(token, main, "5000")),
                        Map.of("description", "Cable pulling labour", "quantity", "1", "unitPrice", "200000",
                                "taxCode", "B", "accountId", subcontract))));
        String poId = po.at("/header/id").asString();
        assertThat(po.at("/header/number").asString()).isEqualTo("PO-000001");
        assertThat(po.at("/header/total").decimalValue()).isEqualByComparingTo("1392000");

        // A draft order cannot be billed; approving it records the approver.
        send(token, "POST", "/api/v1/purchasing/orders/" + poId + "/bill", Map.of("supplierInvoiceNumber", "X"), 409);
        JsonNode approved = send(token, "POST", "/api/v1/purchasing/orders/" + poId + "/approve", null, 200);
        assertThat(approved.at("/header/status").asString()).isEqualTo("APPROVED");
        assertThat(approved.at("/header/approvedByName").asString()).startsWith("Admin");
        send(token, "PUT", "/api/v1/purchasing/orders/" + poId, Map.of("entityId", main, "supplierId", cables,
                "lines", List.of(line("Changed", "1", "1", "B"))), 409);

        // Bill the order and post it: the order closes because it is fully billed.
        JsonNode bill = send(token, "POST", "/api/v1/purchasing/orders/" + poId + "/bill",
                Map.of("supplierInvoiceNumber", "CBL-7781"), 201);
        String billId = bill.at("/header/id").asString();
        JsonNode posted = send(token, "POST", "/api/v1/purchasing/bills/" + billId + "/post", null, 200);
        assertThat(posted.at("/header/number").asString()).isEqualTo("BILL-000001");
        assertThat(getJson(token, "/api/v1/purchasing/orders/" + poId).at("/header/status").asString()).isEqualTo("CLOSED");

        assertThat(balance(token, main, "2000")).isEqualByComparingTo("-1392000");
        assertThat(balance(token, main, "1200")).isEqualByComparingTo("192000");
        assertThat(balance(token, main, "5000")).isEqualByComparingTo("1000000");
        assertThat(balance(token, main, "5010")).isEqualByComparingTo("200000");

        // The same supplier invoice number cannot be entered twice.
        send(token, "POST", "/api/v1/purchasing/bills", Map.of("entityId", main, "supplierId", cables,
                "supplierInvoiceNumber", "cbl-7781", "lines", List.of(line("Dup", "1", "1", "B"))), 409);

        // Pay it, withholding 2% VAT on the net and 3% income tax on the labour.
        JsonNode payment = postJson(token, "/api/v1/purchasing/payments", Map.of(
                "entityId", main, "supplierId", cables, "bankAccountId", accountId(token, main, "1010"),
                "amount", "1362000", "withheldVat", "24000", "withheldTax", "6000",
                "allocations", List.of(Map.of("billId", billId, "amount", "1392000"))));
        assertThat(payment.at("/payment/number").asString()).isEqualTo("PAY-000001");
        assertThat(balance(token, main, "2000")).isZero();
        assertThat(balance(token, main, "1010")).isEqualByComparingTo("-1362000");
        assertThat(balance(token, main, "2110")).isEqualByComparingTo("-24000");
        assertThat(balance(token, main, "2120")).isEqualByComparingTo("-6000");
        assertThat(getJson(token, "/api/v1/purchasing/reports/ap-aging?entityId=" + main).size()).isZero();
    }

    @Test
    void approvalNeedsThePermissionAndViewersOnlyRead() throws Exception {
        Tenant tenant = provisionTenant("approve");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID s = supplier(token, "OFFICE", "KES");
        String poId = postJson(token, "/api/v1/purchasing/orders", Map.of("entityId", main, "supplierId", s,
                "lines", List.of(line("Printer toner", "4", "6500", "B")))).at("/header/id").asString();

        String viewer = viewerToken(tenant);
        getJson(viewer, "/api/v1/purchasing/orders?entityId=" + main);
        send(viewer, "POST", "/api/v1/purchasing/orders/" + poId + "/approve", null, 403);

        // Cancel an unbilled order.
        send(token, "POST", "/api/v1/purchasing/orders/" + poId + "/status", Map.of("status", "CANCELLED"), 200);
        send(token, "POST", "/api/v1/purchasing/orders/" + poId + "/approve", null, 409);
    }

    @Test
    void foreignBillPaidAtAnotherRateBooksTheDifference() throws Exception {
        Tenant tenant = provisionTenant("fxbuy");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID s = supplier(token, "LOADCELL", "USD");
        String billId = postJson(token, "/api/v1/purchasing/bills", Map.of("entityId", main, "supplierId", s,
                "supplierInvoiceNumber", "LC-100", "exchangeRate", "128",
                "lines", List.of(line("Load cells, 50 t", "4", "250", "C")))).at("/header/id").asString();
        send(token, "POST", "/api/v1/purchasing/bills/" + billId + "/post", null, 200);
        assertThat(balance(token, main, "2000")).isEqualByComparingTo("-128000");

        postJson(token, "/api/v1/purchasing/payments", Map.of("entityId", main, "supplierId", s,
                "bankAccountId", accountId(token, main, "1020"), "exchangeRate", "130", "amount", "1000",
                "allocations", List.of(Map.of("billId", billId, "amount", "1000"))));
        assertThat(balance(token, main, "2000")).isZero();
        assertThat(balance(token, main, "1020")).isEqualByComparingTo("-130000");
        assertThat(balance(token, main, "7000")).isEqualByComparingTo("2000");
    }
}
