package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

class SalesTest extends ApiTestSupport {

    @Autowired
    JdbcClient jdbc;

    private UUID customer(String token, String code, String currency) throws Exception {
        JsonNode c = postJson(token, "/api/v1/sales/customers", Map.of(
                "code", code, "name", code + " Ltd", "kraPin", "P051234567X", "currency", currency,
                "paymentTermsDays", 30));
        return UUID.fromString(c.get("id").asString());
    }

    private static Map<String, Object> line(String description, String qty, String price, String tax) {
        return Map.of("description", description, "quantity", qty, "unitPrice", price, "taxCode", tax);
    }

    /** Balance of one account in the trial balance, debit positive. */
    private BigDecimal balance(String token, UUID entity, String code) throws Exception {
        for (JsonNode r : getJson(token, "/api/v1/accounting/reports/trial-balance?entityId=" + entity).get("rows")) {
            if (r.get("code").asString().equals(code)) {
                return r.get("debit").decimalValue().subtract(r.get("credit").decimalValue());
            }
        }
        return BigDecimal.ZERO;
    }

    @Test
    void quoteToInvoiceToReceiptPostsTheRightEntries() throws Exception {
        Tenant tenant = provisionTenant("sales");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID kr = customer(token, "KR", "KES");

        // Quotation: 2 x 50,000 at 16% VAT plus 10,000 exempt training.
        JsonNode quote = postJson(token, "/api/v1/sales/quotations", Map.of(
                "entityId", main, "customerId", kr,
                "lines", List.of(line("Cat6A structured cabling, block A", "2", "50000", "B"),
                        line("Operator training", "1", "10000", "A"))));
        assertThat(quote.at("/header/number").asString()).isEqualTo("QUO-000001");
        assertThat(quote.at("/header/total").decimalValue()).isEqualByComparingTo("126000");

        // Turn it into a draft invoice and post it.
        String quoteId = quote.at("/header/id").asString();
        JsonNode draft = postJson(token, "/api/v1/sales/quotations/" + quoteId + "/invoice", null);
        assertThat(draft.at("/header/status").asString()).isEqualTo("DRAFT");
        String invoiceId = draft.at("/header/id").asString();
        JsonNode posted = send(token, "POST", "/api/v1/sales/invoices/" + invoiceId + "/post", null, 200);
        assertThat(posted.at("/header/number").asString()).isEqualTo("INV-000001");
        assertThat(posted.at("/header/balanceDue").decimalValue()).isEqualByComparingTo("126000");
        assertThat(getJson(token, "/api/v1/sales/quotations/" + quoteId).at("/header/status").asString())
                .isEqualTo("INVOICED");

        assertThat(balance(token, main, "1100")).isEqualByComparingTo("126000");
        assertThat(balance(token, main, "2100")).isEqualByComparingTo("-16000");
        assertThat(balance(token, main, "4000")).isEqualByComparingTo("-110000");

        // Partial credit note for the training line.
        JsonNode credit = send(token, "POST", "/api/v1/sales/invoices/" + invoiceId + "/credit-note", Map.of(
                "reason", "Training not delivered", "lines", List.of(line("Operator training", "1", "10000", "A"))), 201);
        assertThat(credit.at("/header/number").asString()).isEqualTo("CRN-000001");
        assertThat(getJson(token, "/api/v1/sales/invoices/" + invoiceId).at("/header/balanceDue").decimalValue())
                .isEqualByComparingTo("116000");

        // The customer pays 113,680 and withholds 2% VAT (2,000) and... rest settles the invoice.
        UUID bank = accountId(token, main, "1010");
        JsonNode receipt = postJson(token, "/api/v1/sales/receipts", Map.of(
                "entityId", main, "customerId", kr, "bankAccountId", bank, "method", "BANK_TRANSFER",
                "amount", "114000", "withheldVat", "2000",
                "allocations", List.of(Map.of("invoiceId", invoiceId, "amount", "116000"))));
        assertThat(receipt.at("/receipt/number").asString()).isEqualTo("RCT-000001");
        assertThat(getJson(token, "/api/v1/sales/invoices/" + invoiceId).at("/header/balanceDue").decimalValue())
                .isZero();

        assertThat(balance(token, main, "1100")).isZero();
        assertThat(balance(token, main, "1010")).isEqualByComparingTo("114000");
        assertThat(balance(token, main, "1210")).isEqualByComparingTo("2000");
        JsonNode tb = getJson(token, "/api/v1/accounting/reports/trial-balance?entityId=" + main);
        assertThat(tb.get("totalDebit").decimalValue()).isEqualByComparingTo(tb.get("totalCredit").decimalValue());

        // Over-allocating or paying a settled invoice is refused.
        send(token, "POST", "/api/v1/sales/receipts", Map.of(
                "entityId", main, "customerId", kr, "bankAccountId", bank, "amount", "1",
                "allocations", List.of(Map.of("invoiceId", invoiceId, "amount", "1"))), 422);
    }

    @Test
    void foreignCurrencyInvoicesClearExactlyAndBookExchangeDifferences() throws Exception {
        Tenant tenant = provisionTenant("fx");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID djibouti = customer(token, "DJ-PORT", "USD");

        Map<String, Object> body = new HashMap<>(Map.of(
                "entityId", main, "customerId", djibouti, "exchangeRate", "129.35",
                "lines", List.of(line("Rail weighbridge calibration", "3", "333.33", "C"))));
        JsonNode draft = postJson(token, "/api/v1/sales/invoices", body);
        assertThat(draft.at("/header/currency").asString()).isEqualTo("USD");
        String id = draft.at("/header/id").asString();
        send(token, "POST", "/api/v1/sales/invoices/" + id + "/post", null, 200);
        // 999.99 USD at 129.35 = 129,348.71 KES
        assertThat(balance(token, main, "1100")).isEqualByComparingTo("129348.71");

        // A base-currency rate other than 1 is refused; a foreign invoice needs a rate.
        body.put("exchangeRate", null);
        send(token, "POST", "/api/v1/sales/invoices", body, 422);

        // Paid in two parts at a different rate: AR clears to exactly zero, the rest is FX.
        UUID usdBank = accountId(token, main, "1020");
        for (String amount : new String[] {"333.33", "666.66"}) {
            postJson(token, "/api/v1/sales/receipts", Map.of(
                    "entityId", main, "customerId", djibouti, "bankAccountId", usdBank, "exchangeRate", "130",
                    "amount", amount, "allocations", List.of(Map.of("invoiceId", id, "amount", amount))));
        }
        assertThat(balance(token, main, "1100")).isZero();
        assertThat(balance(token, main, "1020")).isEqualByComparingTo("129998.70");
        assertThat(balance(token, main, "7000")).isEqualByComparingTo("-649.99");
    }

    @Test
    void postedInvoicesAreFrozenAndDraftsAreEditable() throws Exception {
        Tenant tenant = provisionTenant("freeze");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID c = customer(token, "ACME", "KES");
        Map<String, Object> body = Map.of("entityId", main, "customerId", c,
                "lines", List.of(line("Support retainer, December", "1", "80000", "B")));

        String id = postJson(token, "/api/v1/sales/invoices", body).at("/header/id").asString();
        JsonNode edited = send(token, "PUT", "/api/v1/sales/invoices/" + id, Map.of("entityId", main, "customerId", c,
                "lines", List.of(line("Support retainer, December", "1", "90000", "B"))), 200);
        assertThat(edited.at("/header/total").decimalValue()).isEqualByComparingTo("104400");
        send(token, "POST", "/api/v1/sales/invoices/" + id + "/post", null, 200);

        send(token, "PUT", "/api/v1/sales/invoices/" + id, body, 409);
        send(token, "POST", "/api/v1/sales/invoices/" + id + "/post", null, 409);

        // Even bypassing the API, the database refuses to change a posted invoice.
        assertThatThrownBy(() -> TenantContext.callAs(tenant.id(),
                () -> jdbc.sql("UPDATE sales_invoices SET total = 1 WHERE id = CAST(:id AS uuid)").param("id", id).update()))
                .hasStackTraceContaining("can no longer be changed");
        assertThatThrownBy(() -> TenantContext.callAs(tenant.id(),
                () -> jdbc.sql("DELETE FROM sales_invoice_lines WHERE invoice_id = CAST(:id AS uuid)").param("id", id).update()))
                .hasStackTraceContaining("cannot be changed");

        // A viewer can read sales but not post.
        String viewer = viewerToken(tenant);
        getJson(viewer, "/api/v1/sales/invoices?entityId=" + main);
        send(viewer, "POST", "/api/v1/sales/invoices", body, 403);
    }

    @Test
    void ageingBucketsOpenInvoicesByDaysOverdue() throws Exception {
        Tenant tenant = provisionTenant("aging");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID c = customer(token, "LATE", "KES");
        LocalDate old = LocalDate.now().minusDays(75);
        String id = postJson(token, "/api/v1/sales/invoices", Map.of("entityId", main, "customerId", c,
                "invoiceDate", old.toString(), "dueDate", old.plusDays(30).toString(),
                "lines", List.of(line("Data centre audit", "1", "50000", "A")))).at("/header/id").asString();
        send(token, "POST", "/api/v1/sales/invoices/" + id + "/post", null, 200);

        JsonNode aging = getJson(token, "/api/v1/sales/reports/ar-aging?entityId=" + main);
        assertThat(aging.size()).isEqualTo(1);
        assertThat(aging.get(0).get("days31To60").decimalValue()).isEqualByComparingTo("50000");
        assertThat(aging.get(0).get("total").decimalValue()).isEqualByComparingTo("50000");

        JsonNode customers = getJson(token, "/api/v1/sales/customers?entityId=" + main);
        assertThat(customers.get(0).get("balance").decimalValue()).isEqualByComparingTo("50000");
    }
}
