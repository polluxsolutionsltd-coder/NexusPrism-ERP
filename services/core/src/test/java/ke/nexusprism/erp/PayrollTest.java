package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
import tools.jackson.databind.JsonNode;

class PayrollTest extends ApiTestSupport {

    private String employee(String token, UUID entity, String code, String name, String type, String hired) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("entityId", entity, "code", code, "name", name,
                "employmentType", type, "kraPin", "A00000000" + code.charAt(code.length() - 1) + "K"));
        if (hired != null) {
            body.put("hireDate", hired);
        }
        return postJson(token, "/api/v1/hr/employees", body).at("/employee/id").asString();
    }

    private JsonNode slipOf(JsonNode run, String code) {
        for (JsonNode s : run.get("payslips")) {
            if (s.get("staffCode").asString().equals(code)) {
                return s;
            }
        }
        throw new AssertionError("no payslip for " + code);
    }

    private byte[] bytes(String token, String path) throws Exception {
        return mvc.perform(get(path).header("Authorization", bearer(token))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
    }

    @Test
    void monthlyAndHourlyPayrollPostsToTheLedger() throws Exception {
        Tenant tenant = provisionTenant("pay");
        String admin = loginAdmin(tenant);
        UUID main = entityId(admin, "MAIN");
        assertThat(getJson(admin, "/api/v1/payroll/rates").size()).isEqualTo(2);

        String a = employee(admin, main, "E1", "Amina Hassan", "PERMANENT", "2024-01-08");
        String b = employee(admin, main, "E2", "Brian Otieno", "CASUAL", "2025-06-01");
        String c = employee(admin, main, "E3", "Carol Njeri", "PERMANENT", "2026-11-16");
        String d = employee(admin, main, "E4", "Dan Mutua", "CONSULTANT", null);

        String p = "/api/v1/payroll/employees/";
        send(admin, "PUT", p + a, Map.of("payBasis", "MONTHLY", "basicSalary", "100000", "paymentMethod", "BANK"), 422);
        send(admin, "PUT", p + a, Map.of("payBasis", "MONTHLY", "basicSalary", "100000", "paymentMethod", "BANK",
                "bankName", "KCB", "bankBranch", "Kiserian", "bankAccount", "1234567890"), 200);
        send(admin, "PUT", p + b, Map.of("payBasis", "HOURLY", "hourlyRate", "500", "paymentMethod", "MPESA",
                "mpesaPhone", "0712 345 678"), 200);
        send(admin, "PUT", p + c, Map.of("payBasis", "MONTHLY", "basicSalary", "42000", "paymentMethod", "CASH"), 200);
        send(admin, "PUT", p + d, Map.of("payBasis", "MONTHLY", "basicSalary", "50000", "paymentMethod", "CASH"), 422);
        // A house allowance every month and a SACCO deduction.
        send(admin, "POST", p + a + "/items", Map.of("kind", "EARNING", "name", "House allowance", "amount", "15000",
                "taxable", true, "fromMonth", "2026-01-01"), 200);
        send(admin, "POST", p + a + "/items", Map.of("kind", "DEDUCTION", "name", "SACCO", "amount", "5000",
                "fromMonth", "2026-01-01", "toMonth", "2026-10-01"), 200);

        // Brian's approved hours in November.
        String project = postJson(admin, "/api/v1/projects", Map.of("entityId", main, "name", "Site works",
                "origin", "INTERNAL")).at("/project/id").asString();
        JsonNode entries = postJson(admin, "/api/v1/projects/timesheets", Map.of("entityId", main, "staffId", b,
                "entries", List.of(Map.of("projectId", project, "workDate", "2026-11-09", "hours", "8"),
                        Map.of("projectId", project, "workDate", "2026-11-10", "hours", "8"))));
        send(admin, "POST", "/api/v1/projects/timesheets/approve",
                Map.of("ids", List.of(entries.get(0).get("id").asString(), entries.get(1).get("id").asString())), 200);

        JsonNode run = postJson(admin, "/api/v1/payroll/runs", Map.of("entityId", main, "period", "2026-11-01",
                "payDate", "2026-11-27"));
        String runId = run.at("/run/id").asString();
        assertThat(run.at("/run/number").asString()).isEqualTo("PAY-2026-11");
        assertThat(run.get("payslips").size()).isEqualTo(3);
        // 115,000 taxable: the SACCO deduction ended in October.
        JsonNode sa = slipOf(run, "E1");
        assertThat(sa.get("grossPay").decimalValue()).isEqualByComparingTo("115000");
        assertThat(sa.get("otherDeductions").decimalValue()).isZero();
        assertThat(slipOf(run, "E2").get("grossPay").decimalValue()).isEqualByComparingTo("8000");
        // Carol joined on 16 November: 11 of November's 21 working days.
        assertThat(slipOf(run, "E3").get("grossPay").decimalValue()).isEqualByComparingTo("22000");
        send(admin, "POST", "/api/v1/payroll/runs", Map.of("entityId", main, "period", "2026-11-01",
                "payDate", "2026-11-27"), 409);

        // Overtime for Brian, then back to the figures from the worked example for Amina.
        String sb = slipOf(run, "E2").get("id").asString();
        JsonNode withOt = send(admin, "POST", "/api/v1/payroll/payslips/" + sb + "/lines", Map.of("kind", "EARNING",
                "name", "Overtime", "amount", "1500"), 200);
        assertThat(withOt.at("/payslip/grossPay").decimalValue()).isEqualByComparingTo("9500");
        for (JsonNode item : getJson(admin, p + a).get("items")) {
            if (item.get("name").asString().equals("House allowance")) {
                send(admin, "DELETE", p + a + "/items/" + item.get("id").asString(), null, 200);
            }
        }
        run = send(admin, "POST", "/api/v1/payroll/runs/" + runId + "/recalculate", null, 200);
        assertThat(slipOf(run, "E2").get("grossPay").decimalValue()).isEqualByComparingTo("9500");
        assertThat(slipOf(run, "E2").get("id").asString()).isEqualTo(sb);
        sa = slipOf(run, "E1");
        assertThat(sa.get("paye").decimalValue()).isEqualByComparingTo("19308.35");
        assertThat(sa.get("netPay").decimalValue()).isEqualByComparingTo("70441.65");

        // Pay is private: no payroll access, no salaries.
        String viewer = viewerToken(tenant);
        send(viewer, "GET", "/api/v1/payroll/runs?entityId=" + main, null, 403);
        send(viewer, "GET", "/api/v1/payroll/payslips/" + sa.get("id").asString(), null, 403);
        assertThat(getJson(admin, "/api/v1/hr/employees/" + a).toString()).doesNotContain("100000");

        // Approving posts the run and locks it.
        JsonNode approved = send(admin, "POST", "/api/v1/payroll/runs/" + runId + "/approve", null, 200);
        assertThat(approved.at("/run/status").asString()).isEqualTo("APPROVED");
        assertThat(approved.at("/run/journalNumber").asString()).startsWith("JE-");
        send(admin, "POST", "/api/v1/payroll/payslips/" + slipOf(approved, "E2").get("id").asString() + "/lines", Map.of("kind", "EARNING", "name", "x",
                "amount", "1"), 422);
        send(admin, "POST", "/api/v1/payroll/runs/" + runId + "/recalculate", null, 422);
        send(admin, "DELETE", "/api/v1/payroll/runs/" + runId, null, 422);
        String net = approved.at("/run/netPay").decimalValue().toPlainString();

        String bank = accountId(admin, main, "1010").toString();
        JsonNode paid = send(admin, "POST", "/api/v1/payroll/runs/" + runId + "/pay", Map.of("bankAccountId", bank,
                "paidOn", "2026-11-27", "reference", "EFT batch 44"), 200);
        assertThat(paid.at("/run/status").asString()).isEqualTo("PAID");
        // Net salaries payable is cleared; PAYE is owed to KRA.
        JsonNode tb = getJson(admin, "/api/v1/accounting/reports/trial-balance?entityId=" + main + "&asOf=2026-11-30");
        String tbText = tb.toString();
        assertThat(tbText).contains("PAYE payable").contains("Salaries and wages");
        assertThat(net).isNotEmpty();

        String csv = new String(bytes(admin, "/api/v1/payroll/runs/" + runId + "/files/paye.csv"));
        assertThat(csv).startsWith("PIN of employee,Name of employee").contains("A000000001K,Amina Hassan")
                .contains("19308.35");
        assertThat(new String(bytes(admin, "/api/v1/payroll/runs/" + runId + "/files/payments.csv")))
                .contains("M-PESA 0712 345 678");

        byte[] pdf = bytes(admin, "/api/v1/documents/payslips/" + sa.get("id").asString() + ".pdf");
        var reader = new PdfReader(pdf);
        String text = new PdfTextExtractor(reader).getTextFromPage(1);
        reader.close();
        assertThat(text).contains("PAYSLIP").contains("Amina Hassan").contains("70,441.65").contains("19,308.35");

        // Unpaid leave comes off the salary: 2 of October's 22 working days.
        String unpaid = null;
        for (JsonNode t : getJson(admin, "/api/v1/hr/leave-types")) {
            if (t.get("code").asString().equals("UNPAID")) {
                unpaid = t.get("id").asString();
            }
        }
        String leave = postJson(admin, "/api/v1/hr/leave", Map.of("entityId", main, "staffId", a, "leaveTypeId", unpaid,
                "startDate", "2026-10-05", "endDate", "2026-10-06")).get("id").asString();
        send(admin, "POST", "/api/v1/hr/leave/" + leave + "/approve", Map.of(), 200);
        JsonNode nov = postJson(admin, "/api/v1/payroll/runs", Map.of("entityId", main, "period", "2026-10-01",
                "payDate", "2026-10-28"));
        assertThat(slipOf(nov, "E1").get("grossPay").decimalValue()).isEqualByComparingTo("90909.09");
        assertThat(slipOf(nov, "E1").get("unpaidDays").decimalValue()).isEqualByComparingTo("2");
        // Carol had not joined in October; Brian had no hours.
        assertThat(nov.get("payslips").size()).isEqualTo(1);
    }
}
