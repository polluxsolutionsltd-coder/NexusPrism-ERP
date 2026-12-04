package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class ConsolidationTest extends ApiTestSupport {

    private static Map<String, Object> journalLine(UUID account, String debit, String credit) {
        return Map.of("accountId", account, "debit", debit, "credit", credit);
    }

    private static Map<String, Object> line(String description, String qty, String price, String tax) {
        return Map.of("description", description, "quantity", qty, "unitPrice", price, "taxCode", tax);
    }

    private UUID newEntity(String token, String code, String currency, String country) throws Exception {
        return UUID.fromString(postJson(token, "/api/v1/legal-entities", Map.of("code", code, "name", code + " Ltd",
                "baseCurrency", currency, "countryCode", country)).get("id").asString());
    }

    private UUID partyFor(String token, String field, UUID entity) throws Exception {
        for (JsonNode c : getJson(token, "/api/v1/intercompany/companies")) {
            if (c.get("entityId").asString().equals(entity.toString())) {
                return UUID.fromString(c.get(field).asString());
            }
        }
        throw new AssertionError("No group company " + entity);
    }

    private static JsonNode find(JsonNode lines, String codeOrKind) {
        for (JsonNode l : lines) {
            if ((!l.get("code").isNull() && codeOrKind.equals(l.get("code").asString())) || codeOrKind.equals(l.get("kind").asString())) {
                return l;
            }
        }
        return null;
    }

    private static BigDecimal consolidated(JsonNode lines, String codeOrKind) {
        JsonNode l = find(lines, codeOrKind);
        return l == null ? null : l.get("consolidated").decimalValue();
    }

    private void journal(String token, UUID entity, LocalDate date, String memo, Object... lines) throws Exception {
        postJson(token, "/api/v1/accounting/journals", Map.of("entityId", entity, "date", date.toString(),
                "memo", memo, "lines", List.of(lines)));
    }

    @Test
    void groupIsTranslatedAndIntercompanyEliminated() throws Exception {
        Tenant tenant = provisionTenant("consol");
        String token = loginAdmin(tenant);
        LocalDate today = LocalDate.now();
        LocalDate earlier = today.minusDays(30);
        UUID main = entityId(token, "MAIN");
        UUID mill = newEntity(token, "MILL", "KES", "KE");
        UUID usco = newEntity(token, "USCO", "USD", "US");

        // Before the period: capital and rent in MAIN, capital in the US company.
        journal(token, main, earlier, "Capital", journalLine(accountId(token, main, "1010"), "500000", "0"),
                journalLine(accountId(token, main, "3000"), "0", "500000"));
        journal(token, main, earlier, "Rent", journalLine(accountId(token, main, "6100"), "45000", "0"),
                journalLine(accountId(token, main, "1010"), "0", "45000"));
        journal(token, usco, earlier, "Capital", journalLine(accountId(token, usco, "1010"), "1000", "0"),
                journalLine(accountId(token, usco, "3000"), "0", "1000"));
        // In the period: USD 100 of rent.
        journal(token, usco, today, "Rent", journalLine(accountId(token, usco, "6100"), "100", "0"),
                journalLine(accountId(token, usco, "1010"), "0", "100"));

        // MAIN sells to MILL; MILL books part of it to cost of sales instead of intercompany expense.
        send(token, "POST", "/api/v1/intercompany/setup", null, 200);
        String invoiceId = postJson(token, "/api/v1/sales/invoices", Map.of("entityId", main,
                "customerId", partyFor(token, "customerId", mill),
                "lines", List.of(line("Cabling", "1", "100000", "B"), line("Calibration", "1", "50000", "B"))))
                .at("/header/id").asString();
        String invoiceNumber = send(token, "POST", "/api/v1/sales/invoices/" + invoiceId + "/post", null, 200)
                .at("/header/number").asString();
        String billId = getJson(token, "/api/v1/purchasing/bills?entityId=" + mill).get(0).get("id").asString();
        send(token, "PUT", "/api/v1/purchasing/bills/" + billId, Map.of("entityId", mill,
                "supplierId", partyFor(token, "supplierId", main), "supplierInvoiceNumber", invoiceNumber,
                "lines", List.of(Map.of("description", "Cabling", "quantity", "1", "unitPrice", "100000",
                        "taxCode", "B", "accountId", accountId(token, mill, "5000")),
                        line("Calibration", "1", "50000", "B"))), 200);
        send(token, "POST", "/api/v1/purchasing/bills/" + billId + "/post", null, 200);

        String report = "/api/v1/accounting/consolidation?from=" + today + "&to=" + today;
        // The US company cannot be translated without rates.
        JsonNode missing = send(token, "GET", report, null, 422);
        assertThat(missing.toString()).contains("USD");

        String viewer = viewerToken(tenant);
        Map<String, Object> rate = Map.of("currency", "usd", "periodEnd", today.toString(),
                "closingRate", "130", "averageRate", "128");
        send(viewer, "PUT", "/api/v1/accounting/consolidation/rates", rate, 403);
        send(token, "PUT", "/api/v1/accounting/consolidation/rates", Map.of("currency", "KES",
                "periodEnd", today.toString(), "closingRate", "1", "averageRate", "1"), 422);
        send(token, "PUT", "/api/v1/accounting/consolidation/rates", rate, 200);
        JsonNode rates = getJson(viewer, "/api/v1/accounting/consolidation/rates");
        assertThat(rates.get("groupCurrency").asString()).isEqualTo("KES");
        assertThat(rates.get("currenciesNeeded").get(0).asString()).isEqualTo("USD");
        assertThat(rates.at("/rates/0/closingRate").decimalValue()).isEqualByComparingTo("130");

        JsonNode c = getJson(viewer, report);
        assertThat(c.get("balanced").asBoolean()).isTrue();
        assertThat(c.get("entities").size()).isEqualTo(3);
        JsonNode bs = c.get("balanceSheet");
        JsonNode pl = c.get("profitAndLoss");

        // USD 900 of cash at 130, capital at 130, rent at the average 128; the gap is the reserve.
        JsonNode bank = find(bs, "1010");
        int us = 2;
        assertThat(c.at("/entities/2/code").asString()).isEqualTo("USCO");
        assertThat(bank.get("amounts").get(us).decimalValue()).isEqualByComparingTo("117000");
        assertThat(find(bs, "3000").get("amounts").get(us).decimalValue()).isEqualByComparingTo("130000");
        assertThat(find(pl, "6100").get("amounts").get(us).decimalValue()).isEqualByComparingTo("12800");
        assertThat(c.at("/totals/translationReserve").decimalValue()).isEqualByComparingTo("-200");
        assertThat(consolidated(bs, "TRANSLATION_RESERVE")).isEqualByComparingTo("-200");
        assertThat(consolidated(bs, "EARNINGS_BEFORE")).isEqualByComparingTo("-45000");

        // Intercompany balances and trading cancel out entirely, including the cost of sales part.
        assertThat(consolidated(bs, "1150")).isZero();
        assertThat(consolidated(bs, "2050")).isZero();
        assertThat(consolidated(pl, "4900")).isZero();
        assertThat(consolidated(pl, "5000")).isZero();
        assertThat(consolidated(pl, "6900")).isZero();
        assertThat(find(bs, "IC_DIFFERENCE")).isNull();
        assertThat(find(pl, "IC_DIFFERENCE")).isNull();
        assertThat(c.at("/intercompany/receivables").decimalValue()).isEqualByComparingTo("174000");
        assertThat(c.at("/intercompany/revenue").decimalValue()).isEqualByComparingTo("150000");
        assertThat(c.at("/intercompany/expenses").decimalValue()).isEqualByComparingTo("150000");
        // Group profit is only the US rent; the trading inside the group made none.
        assertThat(c.at("/totals/profit").decimalValue()).isEqualByComparingTo("-12800");
        assertThat(consolidated(bs, "PROFIT")).isEqualByComparingTo("-12800");
        // VAT is real tax owed and is not eliminated.
        assertThat(consolidated(bs, "2100")).isEqualByComparingTo("24000");
        assertThat(c.get("warnings").size()).isZero();

        // An invoice the buyer has not booked yet leaves a visible difference, but the group still balances.
        String second = postJson(token, "/api/v1/sales/invoices", Map.of("entityId", main,
                "customerId", partyFor(token, "customerId", mill),
                "lines", List.of(line("Licence", "1", "10000", "B")))).at("/header/id").asString();
        send(token, "POST", "/api/v1/sales/invoices/" + second + "/post", null, 200);
        c = getJson(token, report);
        assertThat(c.get("balanced").asBoolean()).isTrue();
        assertThat(c.at("/intercompany/balanceDifference").decimalValue()).isEqualByComparingTo("-11600");
        assertThat(c.at("/intercompany/tradingDifference").decimalValue()).isEqualByComparingTo("10000");
        assertThat(consolidated(c.get("balanceSheet"), "IC_DIFFERENCE")).isEqualByComparingTo("-11600");
        assertThat(consolidated(c.get("profitAndLoss"), "IC_DIFFERENCE")).isEqualByComparingTo("10000");
        assertThat(c.at("/totals/profit").decimalValue()).isEqualByComparingTo("-2800");
        assertThat(c.get("warnings").size()).isEqualTo(1);

        send(token, "DELETE", "/api/v1/accounting/consolidation/rates/USD/" + today, null, 204);
        send(token, "GET", report, null, 422);
    }
}
