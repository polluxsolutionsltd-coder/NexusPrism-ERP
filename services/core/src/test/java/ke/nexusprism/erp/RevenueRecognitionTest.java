package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class RevenueRecognitionTest extends ApiTestSupport {

    private static Map<String, Object> line(String description, String qty, String price) {
        return new HashMap<>(Map.of("description", description, "quantity", qty, "unitPrice", price, "taxCode", "B"));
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

    /** A month's share of an amount spread by days over a year of 365 days, as the schedules round it. */
    private static BigDecimal share(String amount, int days) {
        return new BigDecimal(amount).multiply(BigDecimal.valueOf(days)).divide(BigDecimal.valueOf(365), 2,
                RoundingMode.HALF_UP);
    }

    @Test
    void servicePeriodsAndArrangementsAreRecognisedAsDelivered() throws Exception {
        Tenant tenant = provisionTenant("ifrs");
        String admin = loginAdmin(tenant);
        UUID main = entityId(admin, "MAIN");
        String customer = postJson(admin, "/api/v1/sales/customers", Map.of("code", "SGR", "name", "Kenya Railways",
                "currency", "KES", "paymentTermsDays", 30)).get("id").asString();

        // An invoice for a year of support (2026) and a one-off calibration.
        var support = line("Support 2026", "1", "12000");
        support.put("serviceFrom", "2026-01-01");
        support.put("serviceTo", "2026-12-31");
        var halfPeriod = line("Bad", "1", "1");
        halfPeriod.put("serviceFrom", "2026-01-01");
        send(admin, "POST", "/api/v1/sales/invoices", Map.of("entityId", main, "customerId", customer,
                "lines", List.of(halfPeriod)), 422);
        String inv = postJson(admin, "/api/v1/sales/invoices", Map.of("entityId", main, "customerId", customer,
                "invoiceDate", "2026-01-05", "lines", List.of(support, line("Calibration", "1", "5000"))))
                .at("/header/id").asString();
        JsonNode posted = send(admin, "POST", "/api/v1/sales/invoices/" + inv + "/post", null, 200);
        assertThat(posted.at("/lines/0/serviceTo").asString()).isEqualTo("2026-12-31");
        // Only the calibration is income now; the support waits in deferred revenue.
        assertThat(balance(admin, main, "4000")).isEqualByComparingTo("-5000");
        assertThat(balance(admin, main, "2410")).isEqualByComparingTo("-12000");
        JsonNode schedules = getJson(admin, "/api/v1/revenue/schedules?entityId=" + main);
        assertThat(schedules.size()).isEqualTo(1);
        assertThat(schedules.get(0).get("remaining").decimalValue()).isEqualByComparingTo("12000");

        // Recognising to the end of March posts January, February and March, by days.
        String viewer = viewerToken(tenant);
        send(viewer, "POST", "/api/v1/revenue/recognise", Map.of("entityId", main), 403);
        BigDecimal q1 = share("12000", 31).add(share("12000", 28)).add(share("12000", 31));
        JsonNode run = send(admin, "POST", "/api/v1/revenue/recognise", Map.of("entityId", main, "upTo", "2026-03-31"), 200);
        assertThat(run.get("journals").size()).isEqualTo(3);
        assertThat(run.at("/journals/1/date").asString()).isEqualTo("2026-02-28");
        assertThat(run.get("recognised").decimalValue()).isEqualByComparingTo(q1);
        assertThat(balance(admin, main, "4000")).isEqualByComparingTo(q1.add(new BigDecimal("5000")).negate());
        assertThat(balance(admin, main, "2410")).isEqualByComparingTo(new BigDecimal("12000").subtract(q1).negate());
        // Running again posts nothing more.
        assertThat(send(admin, "POST", "/api/v1/revenue/recognise", Map.of("entityId", main, "upTo", "2026-03-31"), 200)
                .get("journals").size()).isZero();
        JsonNode position = getJson(admin, "/api/v1/revenue/position?entityId=" + main + "&asOf=2026-03-31");
        assertThat(position.get("deferredRevenueBalance").decimalValue()).isEqualByComparingTo(new BigDecimal("12000").subtract(q1));
        assertThat(position.get("unrecognisedOnInvoices").decimalValue()).isEqualByComparingTo(new BigDecimal("12000").subtract(q1));
        assertThat(position.get("dueNow").decimalValue()).isZero();
        assertThat(position.get("toCome").size()).isEqualTo(9);

        // Crediting the invoice in full: the calibration comes off income at once, and the next run
        // takes back the support recognised so far. Deferred revenue ends at zero.
        send(admin, "POST", "/api/v1/sales/invoices/" + inv + "/credit-note", Map.of("date", "2026-04-02",
                "reason", "Contract withdrawn"), 201);
        send(admin, "POST", "/api/v1/revenue/recognise", Map.of("entityId", main, "upTo", "2026-04-30"), 200);
        assertThat(balance(admin, main, "4000")).isEqualByComparingTo("0");
        assertThat(balance(admin, main, "2410")).isEqualByComparingTo("0");
        // The invoice's and the credit note's schedules cancel out month by month from here on.
        assertThat(getJson(admin, "/api/v1/revenue/position?entityId=" + main + "&asOf=2026-04-30")
                .get("unrecognisedOnInvoices").decimalValue()).isZero();

        // ---- an arrangement: a weighbridge, its installation and a year of support for 1,000,000 ----
        Map<String, Object> hardware = Map.of("description", "Weighbridge WB-80", "standalonePrice", "800000",
                "pattern", "POINT_IN_TIME");
        Map<String, Object> install = Map.of("description", "Installation and commissioning",
                "standalonePrice", "100000", "pattern", "POINT_IN_TIME");
        Map<String, Object> care = Map.of("description", "Support 2026", "standalonePrice", "200000",
                "pattern", "OVER_TIME", "startDate", "2026-01-01", "endDate", "2026-12-31");
        Map<String, Object> arrangement = new HashMap<>(Map.of("entityId", main, "customerId", customer,
                "title", "Mombasa weighbridge", "transactionPrice", "1000000", "contractDate", "2026-01-02",
                "obligations", List.of(hardware, install, care)));
        Map<String, Object> bad = new HashMap<>(arrangement);
        bad.put("obligations", List.of(Map.of("description", "Support", "standalonePrice", "1", "pattern", "OVER_TIME")));
        send(admin, "POST", "/api/v1/revenue/arrangements", bad, 422);
        JsonNode ra = postJson(admin, "/api/v1/revenue/arrangements", arrangement);
        String raId = ra.at("/arrangement/id").asString();
        assertThat(ra.at("/arrangement/number").asString()).isEqualTo("RA-000001");
        JsonNode active = send(admin, "POST", "/api/v1/revenue/arrangements/" + raId + "/activate", null, 200);
        assertThat(active.at("/arrangement/status").asString()).isEqualTo("ACTIVE");
        assertThat(active.at("/obligations/0/allocatedPrice").decimalValue()).isEqualByComparingTo("727272.73");
        assertThat(active.at("/obligations/1/allocatedPrice").decimalValue()).isEqualByComparingTo("90909.09");
        assertThat(active.at("/obligations/2/allocatedPrice").decimalValue()).isEqualByComparingTo("181818.18");
        send(admin, "PUT", "/api/v1/revenue/arrangements/" + raId, arrangement, 422);

        // A 50% deposit invoice. It must be in the base currency.
        Map<String, Object> deposit = new HashMap<>(Map.of("entityId", main, "customerId", customer,
                "invoiceDate", "2026-01-10", "revenueArrangementId", raId,
                "lines", List.of(line("Deposit, Mombasa weighbridge", "1", "500000"))));
        Map<String, Object> usd = new HashMap<>(deposit);
        usd.put("currency", "USD");
        usd.put("exchangeRate", "129");
        send(admin, "POST", "/api/v1/sales/invoices", usd, 422);
        String dep = postJson(admin, "/api/v1/sales/invoices", deposit).at("/header/id").asString();
        assertThat(send(admin, "POST", "/api/v1/sales/invoices/" + dep + "/post", null, 200)
                .at("/header/revenueArrangementNumber").asString()).isEqualTo("RA-000001");
        assertThat(balance(admin, main, "2410")).isEqualByComparingTo("-500000");

        // The weighbridge is delivered on 10 February; support runs all year.
        String hw = active.at("/obligations/0/id").asString();
        String supportId = active.at("/obligations/2/id").asString();
        send(admin, "POST", "/api/v1/revenue/arrangements/" + raId + "/obligations/" + supportId + "/satisfy",
                Map.of("date", "2026-02-10"), 422);
        send(admin, "POST", "/api/v1/revenue/arrangements/" + raId + "/obligations/" + hw + "/satisfy",
                Map.of("date", "2099-01-01"), 422);
        send(admin, "POST", "/api/v1/revenue/arrangements/" + raId + "/obligations/" + hw + "/satisfy",
                Map.of("date", "2026-02-10"), 200);
        send(admin, "POST", "/api/v1/revenue/arrangements/" + raId + "/obligations/" + hw + "/satisfy",
                Map.of("date", "2026-02-10"), 422);
        send(admin, "POST", "/api/v1/revenue/recognise", Map.of("entityId", main, "upTo", "2026-06-30"), 200);

        BigDecimal supportH1 = share("181818.18", 31).add(share("181818.18", 28)).add(share("181818.18", 31))
                .add(share("181818.18", 30)).add(share("181818.18", 31)).add(share("181818.18", 30));
        BigDecimal recognised = new BigDecimal("727272.73").add(supportH1);
        JsonNode detail = getJson(admin, "/api/v1/revenue/arrangements/" + raId);
        assertThat(detail.at("/arrangement/billed").decimalValue()).isEqualByComparingTo("500000");
        assertThat(detail.at("/arrangement/recognised").decimalValue()).isEqualByComparingTo(recognised);
        // More delivered than invoiced: a contract asset.
        assertThat(detail.at("/arrangement/contractAsset").decimalValue())
                .isEqualByComparingTo(recognised.subtract(new BigDecimal("500000")));
        assertThat(detail.at("/arrangement/contractLiability").decimalValue()).isZero();
        assertThat(detail.at("/obligations/0/recognised").decimalValue()).isEqualByComparingTo("727272.73");
        assertThat(detail.at("/obligations/1/recognised").decimalValue()).isZero();
        assertThat(detail.get("invoices").size()).isEqualTo(1);
        assertThat(balance(admin, main, "2410")).isEqualByComparingTo(recognised.subtract(new BigDecimal("500000")));
        assertThat(getJson(admin, "/api/v1/revenue/position?entityId=" + main + "&asOf=2026-06-30")
                .get("contractAssets").decimalValue()).isEqualByComparingTo(recognised.subtract(new BigDecimal("500000")));

        // Invoiced, so it cannot be cancelled; a draft one can.
        send(admin, "POST", "/api/v1/revenue/arrangements/" + raId + "/cancel", null, 422);
        String other = postJson(admin, "/api/v1/revenue/arrangements", arrangement).at("/arrangement/id").asString();
        assertThat(send(admin, "POST", "/api/v1/revenue/arrangements/" + other + "/cancel", null, 200)
                .at("/arrangement/status").asString()).isEqualTo("CANCELLED");
        assertThat(getJson(viewer, "/api/v1/revenue/arrangements?entityId=" + main).size()).isEqualTo(2);
    }
}
