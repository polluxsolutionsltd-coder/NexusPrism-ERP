package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
import tools.jackson.databind.JsonNode;

class PayrollCountryPacksTest extends ApiTestSupport {

    private UUID company(String token, String code, String currency, String country) throws Exception {
        return UUID.fromString(postJson(token, "/api/v1/legal-entities", Map.of("code", code, "name", code + " Ltd",
                "taxPin", "100" + code, "baseCurrency", currency, "countryCode", country)).get("id").asString());
    }

    private void employee(String token, UUID entity, String code, String salary) throws Exception {
        String id = postJson(token, "/api/v1/hr/employees", Map.of("entityId", entity, "code", code,
                "name", "Staff " + code, "employmentType", "PERMANENT", "hireDate", "2024-01-08",
                "kraPin", "TIN" + code)).at("/employee/id").asString();
        send(token, "PUT", "/api/v1/payroll/employees/" + id, Map.of("payBasis", "MONTHLY", "basicSalary", salary,
                "paymentMethod", "CASH"), 200);
    }

    private JsonNode contribution(JsonNode slip, String code) {
        for (JsonNode c : slip.get("statutory")) {
            if (c.get("code").asString().equals(code)) {
                return c;
            }
        }
        throw new AssertionError("no " + code);
    }

    private String text(byte[] pdf) throws Exception {
        var reader = new PdfReader(pdf);
        try {
            return new PdfTextExtractor(reader).getTextFromPage(1);
        } finally {
            reader.close();
        }
    }

    private byte[] bytes(String token, String path) throws Exception {
        return mvc.perform(get(path).header("Authorization", bearer(token))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
    }

    @Test
    void ugandaAndRwandaPayrollFollowTheirOwnRules() throws Exception {
        Tenant tenant = provisionTenant("paypack");
        String admin = loginAdmin(tenant);
        UUID uganda = company(admin, "PUG", "UGX", "UG");
        UUID rwanda = company(admin, "PRW", "RWF", "RW");
        UUID djibouti = company(admin, "PDJ", "DJF", "DJ");
        assertThat(getJson(admin, "/api/v1/payroll/country-rates?country=TZ").get(0).get("contributions").size())
                .isEqualTo(3);
        send(admin, "GET", "/api/v1/payroll/country-rates?country=KE", null, 422);

        // Uganda: PAYE on the full salary (NSSF is not deductible), NSSF 5% and 10%.
        employee(admin, uganda, "U1", "2000000");
        JsonNode run = postJson(admin, "/api/v1/payroll/runs", Map.of("entityId", uganda, "period", "2026-11-01",
                "payDate", "2026-11-27"));
        JsonNode slip = run.get("payslips").get(0);
        assertThat(slip.get("countryCode").asString()).isEqualTo("UG");
        assertThat(slip.get("paye").decimalValue()).isEqualByComparingTo("488250");
        assertThat(contribution(slip, "NSSF").get("employee").decimalValue()).isEqualByComparingTo("100000");
        assertThat(contribution(slip, "NSSF").get("employer").decimalValue()).isEqualByComparingTo("200000");
        assertThat(slip.get("netPay").decimalValue()).isEqualByComparingTo("1411750");
        assertThat(slip.get("nssfTier1").decimalValue()).isZero();

        // Approving posts the contributions to their own payable account.
        String runId = run.at("/run/id").asString();
        send(admin, "POST", "/api/v1/payroll/runs/" + runId + "/approve", null, 200);
        String tb = getJson(admin, "/api/v1/accounting/reports/trial-balance?entityId=" + uganda
                + "&asOf=2026-11-30").toString();
        assertThat(tb).contains("Social security and payroll levies payable");
        JsonNode rows = getJson(admin, "/api/v1/accounting/reports/trial-balance?entityId=" + uganda
                + "&asOf=2026-11-30").get("rows");
        for (JsonNode r : rows) {
            switch (r.get("code").asString()) {
                case "2270" -> assertThat(r.get("credit").decimalValue()).isEqualByComparingTo("300000");
                case "2200" -> assertThat(r.get("credit").decimalValue()).isEqualByComparingTo("488250");
                case "6010" -> assertThat(r.get("debit").decimalValue()).isEqualByComparingTo("200000");
                default -> { }
            }
        }
        String csv = new String(bytes(admin, "/api/v1/payroll/runs/" + runId + "/files/contributions.csv"));
        assertThat(csv).contains("NSSF").contains("100000.00").contains("200000.00");
        send(admin, "GET", "/api/v1/payroll/runs/" + runId + "/files/shif.csv", null, 404);

        // Rwanda: RSSB pension, maternity and hazards on gross; CBHI on net pay after tax.
        employee(admin, rwanda, "R1", "500000");
        slip = postJson(admin, "/api/v1/payroll/runs", Map.of("entityId", rwanda, "period", "2026-11-01",
                "payDate", "2026-11-27")).get("payslips").get(0);
        assertThat(slip.get("paye").decimalValue()).isEqualByComparingTo("114000");
        assertThat(contribution(slip, "PENSION").get("employee").decimalValue()).isEqualByComparingTo("30000");
        assertThat(contribution(slip, "HAZARDS").get("employer").decimalValue()).isEqualByComparingTo("10000");
        assertThat(contribution(slip, "CBHI").get("employee").decimalValue()).isEqualByComparingTo("1772.50");
        assertThat(slip.get("statutoryEmployer").decimalValue()).isEqualByComparingTo("41500");
        assertThat(slip.get("netPay").decimalValue()).isEqualByComparingTo("352727.50");
        String pdf = text(bytes(admin, "/api/v1/documents/payslips/" + slip.get("id").asString() + ".pdf"));
        assertThat(pdf).contains("RSSB pension", "CBHI").doesNotContain("NSSF tier", "SHIF");

        // A new rate takes effect for later months, such as Rwanda's pension rising in January.
        JsonNode current = getJson(admin, "/api/v1/payroll/country-rates?country=RW").get(0);
        Map<String, Object> next = new java.util.HashMap<>(json.convertValue(current, Map.class));
        next.put("effectiveFrom", "2027-01-01");
        List<Map<String, Object>> contributions = json.convertValue(current.get("contributions"), List.class);
        contributions.get(0).put("employeeRate", 7);
        contributions.get(0).put("employerRate", 7);
        next.put("contributions", contributions);
        assertThat(send(admin, "POST", "/api/v1/payroll/country-rates", next, 200).size()).isEqualTo(2);
        employee(admin, rwanda, "R2", "500000");
        slip = postJson(admin, "/api/v1/payroll/runs", Map.of("entityId", rwanda, "period", "2027-01-01",
                "payDate", "2027-01-27")).get("payslips").get(0);
        assertThat(contribution(slip, "PENSION").get("employee").decimalValue()).isEqualByComparingTo("35000");

        // Countries without a payroll pack are still refused.
        send(admin, "POST", "/api/v1/payroll/runs", Map.of("entityId", djibouti, "period", "2026-11-01",
                "payDate", "2026-11-27"), 422);
    }
}
