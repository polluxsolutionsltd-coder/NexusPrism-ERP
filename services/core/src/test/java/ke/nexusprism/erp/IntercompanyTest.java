package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class IntercompanyTest extends ApiTestSupport {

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

    private UUID partyFor(String token, String field, UUID entity) throws Exception {
        for (JsonNode c : getJson(token, "/api/v1/intercompany/companies")) {
            if (c.get("entityId").asString().equals(entity.toString())) {
                return UUID.fromString(c.get(field).asString());
            }
        }
        throw new AssertionError("No group company " + entity);
    }

    @Test
    void groupInvoiceIsMirroredCreditedSettledAndReconciled() throws Exception {
        Tenant tenant = provisionTenant("group");
        String token = loginAdmin(tenant);
        UUID pollux = entityId(token, "MAIN");
        UUID mill = UUID.fromString(postJson(token, "/api/v1/legal-entities", Map.of(
                "code", "MILL", "name", "Millenium", "baseCurrency", "KES", "countryCode", "KE")).get("id").asString());

        // Each company becomes a customer and a supplier of the group, once.
        JsonNode setup = send(token, "POST", "/api/v1/intercompany/setup", null, 200);
        assertThat(setup.get("customersCreated").asInt()).isEqualTo(2);
        assertThat(setup.get("suppliersCreated").asInt()).isEqualTo(2);
        assertThat(send(token, "POST", "/api/v1/intercompany/setup", null, 200).get("customersCreated").asInt()).isZero();
        UUID millCustomer = partyFor(token, "customerId", mill);
        UUID polluxSupplier = partyFor(token, "supplierId", pollux);

        // Pollux invoices Millenium for cabling it resells.
        String invoiceId = postJson(token, "/api/v1/sales/invoices", Map.of("entityId", pollux, "customerId", millCustomer,
                "lines", List.of(line("Cat6A installation, Westlands DC", "1", "100000", "B"),
                        line("Weighbridge calibration", "1", "50000", "B")))).at("/header/id").asString();
        JsonNode invoice = send(token, "POST", "/api/v1/sales/invoices/" + invoiceId + "/post", null, 200);
        String invoiceNumber = invoice.at("/header/number").asString();
        assertThat(balance(token, pollux, "1150")).isEqualByComparingTo("174000");
        assertThat(balance(token, pollux, "4900")).isEqualByComparingTo("-150000");

        // Millenium gets a matching draft bill from Pollux.
        JsonNode bills = getJson(token, "/api/v1/purchasing/bills?entityId=" + mill);
        assertThat(bills.size()).isEqualTo(1);
        JsonNode bill = bills.get(0);
        String billId = bill.get("id").asString();
        assertThat(bill.get("status").asString()).isEqualTo("DRAFT");
        assertThat(bill.get("supplierInvoiceNumber").asString()).isEqualTo(invoiceNumber);
        assertThat(bill.get("sourceInvoiceNumber").asString()).isEqualTo(invoiceNumber);
        assertThat(bill.get("total").decimalValue()).isEqualByComparingTo("174000");
        send(token, "POST", "/api/v1/intercompany/invoices/" + invoiceId + "/bill", null, 422);

        JsonNode rec = getJson(token, "/api/v1/intercompany/reconciliation");
        assertThat(rec.at("/items/0/issue").asString()).isEqualTo("BILL_NOT_POSTED");
        assertThat(rec.at("/balances/0/difference").decimalValue()).isEqualByComparingTo("174000");

        // The seller cannot credit until the buyer has posted its bill.
        Map<String, Object> creditBody = Map.of("reason", "Calibration redone free",
                "lines", List.of(line("Weighbridge calibration", "1", "50000", "B")));
        send(token, "POST", "/api/v1/sales/invoices/" + invoiceId + "/credit-note", creditBody, 422);

        // The buyer may choose accounts but the bill must still agree with the invoice.
        UUID cost = accountId(token, mill, "5000");
        send(token, "PUT", "/api/v1/purchasing/bills/" + billId, Map.of("entityId", mill, "supplierId", polluxSupplier,
                "supplierInvoiceNumber", invoiceNumber, "lines", List.of(
                        line("Cat6A installation, Westlands DC", "1", "90000", "B"),
                        line("Weighbridge calibration", "1", "50000", "B"))), 200);
        send(token, "POST", "/api/v1/purchasing/bills/" + billId + "/post", null, 422);
        send(token, "PUT", "/api/v1/purchasing/bills/" + billId, Map.of("entityId", mill, "supplierId", polluxSupplier,
                "supplierInvoiceNumber", invoiceNumber, "lines", List.of(
                        Map.of("description", "Cat6A installation, Westlands DC", "quantity", "1", "unitPrice", "100000",
                                "taxCode", "B", "accountId", cost),
                        line("Weighbridge calibration", "1", "50000", "B"))), 200);
        send(token, "POST", "/api/v1/purchasing/bills/" + billId + "/post", null, 200);
        assertThat(balance(token, mill, "2050")).isEqualByComparingTo("-174000");
        assertThat(balance(token, mill, "1200")).isEqualByComparingTo("24000");
        assertThat(balance(token, mill, "5000")).isEqualByComparingTo("100000");
        assertThat(balance(token, mill, "6900")).isEqualByComparingTo("50000");
        rec = getJson(token, "/api/v1/intercompany/reconciliation");
        assertThat(rec.get("items").size()).isZero();
        assertThat(rec.at("/balances/0/difference").decimalValue()).isZero();

        // A credit note now credits the buyer's bill in the same step.
        send(token, "POST", "/api/v1/sales/invoices/" + invoiceId + "/credit-note", creditBody, 201);
        JsonNode credited = getJson(token, "/api/v1/purchasing/bills/" + billId);
        assertThat(credited.at("/header/balanceDue").decimalValue()).isEqualByComparingTo("116000");
        assertThat(balance(token, mill, "2050")).isEqualByComparingTo("-116000");
        assertThat(balance(token, mill, "1200")).isEqualByComparingTo("16000");
        assertThat(balance(token, mill, "5000").add(balance(token, mill, "6900"))).isEqualByComparingTo("100000");
        assertThat(balance(token, pollux, "1150")).isEqualByComparingTo("116000");

        // Millenium pays; until Pollux records the receipt the two sides differ.
        postJson(token, "/api/v1/purchasing/payments", Map.of("entityId", mill, "supplierId", polluxSupplier,
                "bankAccountId", accountId(token, mill, "1010"), "amount", "116000",
                "allocations", List.of(Map.of("billId", billId, "amount", "116000"))));
        rec = getJson(token, "/api/v1/intercompany/reconciliation");
        assertThat(rec.at("/items/0/issue").asString()).isEqualTo("BALANCE_DIFFERS");
        assertThat(rec.at("/balances/0/difference").decimalValue()).isEqualByComparingTo("116000");

        postJson(token, "/api/v1/sales/receipts", Map.of("entityId", pollux, "customerId", millCustomer,
                "bankAccountId", accountId(token, pollux, "1010"), "method", "BANK_TRANSFER", "amount", "116000",
                "allocations", List.of(Map.of("invoiceId", invoiceId, "amount", "116000"))));
        rec = getJson(token, "/api/v1/intercompany/reconciliation");
        assertThat(rec.get("items").size()).isZero();
        assertThat(rec.at("/balances/0/difference").decimalValue()).isZero();
        assertThat(balance(token, pollux, "1150")).isZero();
        assertThat(balance(token, mill, "2050")).isZero();

        // A bill keyed in by hand from a group company has no invoice to match.
        String manual = postJson(token, "/api/v1/purchasing/bills", Map.of("entityId", mill, "supplierId", polluxSupplier,
                "supplierInvoiceNumber", "PAPER-1", "lines", List.of(line("Site survey", "1", "10000", "B"))))
                .at("/header/id").asString();
        send(token, "POST", "/api/v1/purchasing/bills/" + manual + "/post", null, 200);
        rec = getJson(token, "/api/v1/intercompany/reconciliation");
        assertThat(rec.at("/items/0/issue").asString()).isEqualTo("BILL_WITHOUT_INVOICE");

        // Viewers can read the reconciliation but not set anything up.
        String viewer = viewerToken(tenant);
        getJson(viewer, "/api/v1/intercompany/reconciliation");
        send(viewer, "POST", "/api/v1/intercompany/setup", null, 403);
    }

    @Test
    void cancelledMatchingBillCanBeRecreated() throws Exception {
        Tenant tenant = provisionTenant("recreate");
        String token = loginAdmin(tenant);
        UUID pollux = entityId(token, "MAIN");
        UUID mill = UUID.fromString(postJson(token, "/api/v1/legal-entities", Map.of(
                "code", "MILL", "name", "Millenium", "baseCurrency", "KES", "countryCode", "KE")).get("id").asString());
        send(token, "POST", "/api/v1/intercompany/setup", null, 200);
        String invoiceId = postJson(token, "/api/v1/sales/invoices", Map.of("entityId", pollux,
                "customerId", partyFor(token, "customerId", mill),
                "lines", List.of(line("Software licence", "1", "20000", "B")))).at("/header/id").asString();
        send(token, "POST", "/api/v1/sales/invoices/" + invoiceId + "/post", null, 200);
        String billId = getJson(token, "/api/v1/purchasing/bills?entityId=" + mill).get(0).get("id").asString();
        send(token, "POST", "/api/v1/purchasing/bills/" + billId + "/cancel", null, 200);
        assertThat(getJson(token, "/api/v1/intercompany/reconciliation").at("/items/0/issue").asString())
                .isEqualTo("NO_BILL");
        // The buyer can ask for the matching bill again.
        JsonNode again = send(token, "POST", "/api/v1/intercompany/invoices/" + invoiceId + "/bill", null, 201);
        assertThat(again.get("billId").asString()).isNotEqualTo(billId);
    }
}
