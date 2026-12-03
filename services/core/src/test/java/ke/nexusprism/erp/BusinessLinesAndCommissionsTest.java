package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
import tools.jackson.databind.JsonNode;

class BusinessLinesAndCommissionsTest extends ApiTestSupport {

    private static Map<String, Object> line(String description, String qty, String price, String tax) {
        return Map.of("description", description, "quantity", qty, "unitPrice", price, "taxCode", tax);
    }

    private static Map<String, Object> line(String description, String qty, String price, String tax, UUID businessLine) {
        var m = new HashMap<>(line(description, qty, price, tax));
        m.put("businessLineId", businessLine);
        return m;
    }

    private UUID businessLine(String token, String code) throws Exception {
        for (JsonNode b : getJson(token, "/api/v1/accounting/business-lines")) {
            if (b.get("code").asString().equals(code)) {
                return UUID.fromString(b.get("id").asString());
            }
        }
        throw new AssertionError("No business line " + code);
    }

    private UUID customer(String token, String code) throws Exception {
        JsonNode c = postJson(token, "/api/v1/sales/customers", Map.of(
                "code", code, "name", code + " Ltd", "currency", "KES", "paymentTermsDays", 30));
        return UUID.fromString(c.get("id").asString());
    }

    private String postInvoice(String token, Map<String, Object> body) throws Exception {
        String id = postJson(token, "/api/v1/sales/invoices", body).at("/header/id").asString();
        send(token, "POST", "/api/v1/sales/invoices/" + id + "/post", null, 200);
        return id;
    }

    private static BigDecimal income(JsonNode pnl) {
        return pnl.get("totalIncome").decimalValue();
    }

    private String pdfText(String token, String path) throws Exception {
        byte[] body = mvc.perform(get(path).header("Authorization", bearer(token)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var reader = new PdfReader(body);
        try {
            var extractor = new PdfTextExtractor(reader);
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i <= reader.getNumberOfPages(); i++) {
                sb.append(extractor.getTextFromPage(i)).append('\n');
            }
            return sb.toString();
        } finally {
            reader.close();
        }
    }

    @Test
    void documentsCarryTheirBusinessLineIntoTheBooksPdfsAndReports() throws Exception {
        Tenant tenant = provisionTenant("lines");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID cabling = businessLine(token, "CABLING");
        UUID software = businessLine(token, "SOFTWARE");
        UUID support = businessLine(token, "SUPPORT");
        assertThat(businessLine(token, "HARDWARE")).isNotNull();
        UUID kr = customer(token, "KR");

        // A cabling quotation: its lines take the document's business line.
        JsonNode quote = postJson(token, "/api/v1/sales/quotations", Map.of(
                "entityId", main, "customerId", kr, "businessLineId", cabling,
                "lines", List.of(line("Cat6A cabling, block A", "1", "100000", "B"))));
        assertThat(quote.at("/header/businessLineName").asString()).isEqualTo("Structured cabling");
        assertThat(quote.at("/lines/0/businessLineId").asString()).isEqualTo(cabling.toString());
        String quoteId = quote.at("/header/id").asString();
        assertThat(pdfText(token, "/api/v1/documents/quotations/" + quoteId + ".pdf"))
                .contains("Business line", "Structured cabling");

        // The invoice made from it keeps the business line.
        String cablingInvoice = postJson(token, "/api/v1/sales/quotations/" + quoteId + "/invoice", null)
                .at("/header/id").asString();
        assertThat(getJson(token, "/api/v1/sales/invoices/" + cablingInvoice).at("/header/businessLineId").asString())
                .isEqualTo(cabling.toString());
        send(token, "POST", "/api/v1/sales/invoices/" + cablingInvoice + "/post", null, 200);

        // A software invoice with one support line of its own.
        postInvoice(token, Map.of("entityId", main, "customerId", kr, "businessLineId", software,
                "lines", List.of(line("Portal development", "1", "50000", "B"),
                        line("Annual support", "1", "20000", "B", support))));

        // Profit and loss by business line.
        String pnl = "/api/v1/accounting/reports/profit-and-loss?entityId=" + main + "&from=2000-01-01&to=2100-01-01";
        assertThat(income(getJson(token, pnl))).isEqualByComparingTo("170000");
        assertThat(income(getJson(token, pnl + "&businessLineId=" + cabling))).isEqualByComparingTo("100000");
        assertThat(income(getJson(token, pnl + "&businessLineId=" + software))).isEqualByComparingTo("50000");
        assertThat(income(getJson(token, pnl + "&businessLineId=" + support))).isEqualByComparingTo("20000");

        // Lists and ageing filter by the document's business line.
        assertThat(getJson(token, "/api/v1/sales/invoices?entityId=" + main + "&businessLineId=" + software)).hasSize(1);
        assertThat(getJson(token, "/api/v1/sales/quotations?entityId=" + main + "&businessLineId=" + software)).isEmpty();
        JsonNode aging = getJson(token, "/api/v1/sales/reports/ar-aging?entityId=" + main + "&businessLineId=" + cabling);
        assertThat(aging.get(0).get("total").decimalValue()).isEqualByComparingTo("116000");

        // A receipt for cabling invoices belongs to cabling.
        JsonNode receipt = postJson(token, "/api/v1/sales/receipts", Map.of(
                "entityId", main, "customerId", kr, "bankAccountId", accountId(token, main, "1010"),
                "amount", "116000", "allocations", List.of(Map.of("invoiceId", cablingInvoice, "amount", "116000"))));
        assertThat(receipt.at("/receipt/businessLineName").asString()).isEqualTo("Structured cabling");
        assertThat(pdfText(token, "/api/v1/documents/receipts/" + receipt.at("/receipt/id").asString() + ".pdf"))
                .contains("Structured cabling");
        assertThat(getJson(token, "/api/v1/sales/receipts?entityId=" + main + "&businessLineId=" + software)).isEmpty();

        // Purchase order to bill keeps the business line too.
        JsonNode supplier = postJson(token, "/api/v1/purchasing/suppliers", Map.of(
                "code", "CABLES", "name", "Cable Supplies Ltd", "currency", "KES"));
        JsonNode po = postJson(token, "/api/v1/purchasing/orders", Map.of(
                "entityId", main, "supplierId", supplier.get("id").asString(), "businessLineId", cabling,
                "lines", List.of(line("Cat6A cable boxes", "10", "3000", "B"))));
        String poId = po.at("/header/id").asString();
        assertThat(pdfText(token, "/api/v1/documents/purchase-orders/" + poId + ".pdf")).contains("Structured cabling");
        send(token, "POST", "/api/v1/purchasing/orders/" + poId + "/approve", null, 200);
        JsonNode bill = postJson(token, "/api/v1/purchasing/orders/" + poId + "/bill", Map.of("supplierInvoiceNumber", "CS-1"));
        assertThat(bill.at("/header/businessLineName").asString()).isEqualTo("Structured cabling");
        send(token, "POST", "/api/v1/purchasing/bills/" + bill.at("/header/id").asString() + "/post", null, 200);
        assertThat(getJson(token, pnl + "&businessLineId=" + cabling).get("totalExpenses").decimalValue())
                .isEqualByComparingTo("30000");

        // An inactive business line cannot be chosen.
        send(token, "PUT", "/api/v1/accounting/business-lines/" + software, Map.of("name", "Software", "isActive", false), 200);
        send(token, "POST", "/api/v1/sales/quotations", Map.of("entityId", main, "customerId", kr,
                "businessLineId", software, "lines", List.of(line("App", "1", "10", "B"))), 422);
    }

    @Test
    void agentsEarnCommissionAsCustomersPayAndArePaidThroughABill() throws Exception {
        Tenant tenant = provisionTenant("commission");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID cabling = businessLine(token, "CABLING");
        UUID software = businessLine(token, "SOFTWARE");
        UUID kr = customer(token, "KR");
        UUID bank = accountId(token, main, "1010");

        // An introducer, paid through a supplier record created with them.
        JsonNode agent = postJson(token, "/api/v1/commissions/agents", Map.of(
                "supplier", Map.of("code", "AG-JOHN", "name", "John Kamau", "kraPin", "A012345678Z",
                        "phone", "+254700000000", "bankDetails", "M-PESA 0700000000"),
                "notes", "Introduced KR"));
        String agentId = agent.get("id").asString();
        assertThat(agent.get("name").asString()).isEqualTo("John Kamau");

        // 5% of cabling work for KR, for as long as KR keeps buying, due as KR pays.
        JsonNode agreement = postJson(token, "/api/v1/commissions/agreements", Map.of(
                "entityId", main, "agentId", agentId, "customerId", kr, "businessLineId", cabling,
                "basis", "PERCENT", "rate", "5", "term", "RECURRING", "payableOn", "PAYMENT",
                "startDate", "2000-01-01"));
        assertThat(agreement.get("status").asString()).isEqualTo("ACTIVE");

        // 100,000 cabling + 40,000 software: commission is 5% of the cabling only.
        String inv1 = postInvoice(token, Map.of("entityId", main, "customerId", kr, "businessLineId", cabling,
                "lines", List.of(line("Cabling", "1", "100000", "B"), line("Portal", "1", "40000", "B", software))));
        String list = "/api/v1/commissions?entityId=" + main + "&agentId=" + agentId;
        JsonNode c1 = getJson(token, list + "&invoiceId=" + inv1).get(0);
        assertThat(c1.get("amount").decimalValue()).isEqualByComparingTo("5000");
        assertThat(c1.get("payableNow").decimalValue()).isEqualByComparingTo("0");
        assertThat(c1.get("status").asString()).isEqualTo("AWAITING_PAYMENT");

        // Half paid: half the commission is due.
        postJson(token, "/api/v1/sales/receipts", Map.of("entityId", main, "customerId", kr, "bankAccountId", bank,
                "amount", "81200", "allocations", List.of(Map.of("invoiceId", inv1, "amount", "81200"))));
        c1 = getJson(token, list + "&invoiceId=" + inv1).get(0);
        assertThat(c1.get("payableNow").decimalValue()).isEqualByComparingTo("2500");
        assertThat(c1.get("status").asString()).isEqualTo("DUE");

        // A second invoice, credited in full: no commission on it.
        String inv2 = postInvoice(token, Map.of("entityId", main, "customerId", kr, "businessLineId", cabling,
                "lines", List.of(line("Cabling block B", "1", "10000", "B"))));
        send(token, "POST", "/api/v1/sales/invoices/" + inv2 + "/credit-note", Map.of("reason", "Cancelled"), 201);
        JsonNode c2 = getJson(token, list + "&invoiceId=" + inv2).get(0);
        assertThat(c2.get("amountAfterCredits").decimalValue()).isEqualByComparingTo("0");
        assertThat(c2.get("status").asString()).isEqualTo("CREDITED");

        // Pay out what is due: a draft bill from the agent, charged to commissions paid.
        JsonNode bill = postJson(token, "/api/v1/commissions/payouts", Map.of("entityId", main, "agentId", agentId));
        assertThat(bill.at("/header/status").asString()).isEqualTo("DRAFT");
        assertThat(bill.at("/header/total").decimalValue()).isEqualByComparingTo("2500");
        assertThat(bill.at("/header/businessLineName").asString()).isEqualTo("Structured cabling");
        assertThat(bill.at("/lines/0/expenseAccountId").asString())
                .isEqualTo(accountId(token, main, "6320").toString());
        assertThat(bill.at("/lines/0/description").asString()).contains("5%", "KR Ltd");
        // Nothing more is due until the customer pays more.
        send(token, "POST", "/api/v1/commissions/payouts", Map.of("entityId", main, "agentId", agentId), 422);

        // Cancelling the draft bill releases the commission; bill it again and post it.
        send(token, "POST", "/api/v1/purchasing/bills/" + bill.at("/header/id").asString() + "/cancel", null, 200);
        assertThat(getJson(token, list + "&invoiceId=" + inv1).get(0).get("payableNow").decimalValue())
                .isEqualByComparingTo("2500");
        bill = postJson(token, "/api/v1/commissions/payouts", Map.of("entityId", main, "agentId", agentId,
                "supplierInvoiceNumber", "JK-001"));
        String billId = bill.at("/header/id").asString();
        send(token, "POST", "/api/v1/purchasing/bills/" + billId + "/post", null, 200);

        String pnl = "/api/v1/accounting/reports/profit-and-loss?entityId=" + main + "&from=2000-01-01&to=2100-01-01"
                + "&businessLineId=" + cabling;
        JsonNode cablingPnl = getJson(token, pnl);
        assertThat(cablingPnl.get("totalExpenses").decimalValue()).isEqualByComparingTo("2500");

        // Pay the agent with 5% withholding tax: the commission is then paid.
        postJson(token, "/api/v1/purchasing/payments", Map.of("entityId", main, "supplierId",
                agent.get("supplierId").asString(), "bankAccountId", bank, "amount", "2375", "withheldTax", "125",
                "allocations", List.of(Map.of("billId", billId, "amount", "2500"))));
        JsonNode summary = getJson(token, "/api/v1/commissions/summary?entityId=" + main).get(0);
        assertThat(summary.get("earned").decimalValue()).isEqualByComparingTo("2500");
        assertThat(summary.get("paid").decimalValue()).isEqualByComparingTo("2500");
        assertThat(summary.get("payableNow").decimalValue()).isEqualByComparingTo("0");
        assertThat(summary.get("awaitingPayment").decimalValue()).isEqualByComparingTo("2500");

        // A private statement for the agent: earned, paid, balance and the projection.
        String statement = pdfText(token, "/api/v1/documents/commission-statements/" + agentId + ".pdf?entityId=" + main);
        assertThat(statement).contains("COMMISSION STATEMENT", "PRIVATE", "John Kamau", "Commission earned",
                "Paid to agent", "Balance owed to agent", "PROJECTED COMMISSION", "Next 12 months", "KR Ltd");

        // A one-off finder's fee tied to a quotation, due when its invoice is posted.
        JsonNode agent2 = postJson(token, "/api/v1/commissions/agents", Map.of(
                "supplier", Map.of("code", "AG-MARY", "name", "Mary Wanjiku")));
        JsonNode quote = postJson(token, "/api/v1/sales/quotations", Map.of("entityId", main, "customerId", kr,
                "businessLineId", software, "lines", List.of(line("Mobile app", "1", "200000", "B"))));
        String quoteId = quote.at("/header/id").asString();
        JsonNode fee = postJson(token, "/api/v1/commissions/agreements", Map.of(
                "entityId", main, "agentId", agent2.get("id").asString(), "quotationId", quoteId,
                "basis", "FIXED", "fixedAmount", "15000", "term", "ONE_OFF", "payableOn", "INVOICE"));
        assertThat(fee.get("customerId").asString()).isEqualTo(kr.toString());
        assertThat(getJson(token, "/api/v1/commissions/agreements?entityId=" + main + "&documentId=" + quoteId))
                .hasSize(1);
        String inv3 = postJson(token, "/api/v1/sales/quotations/" + quoteId + "/invoice", null).at("/header/id").asString();
        send(token, "POST", "/api/v1/sales/invoices/" + inv3 + "/post", null, 200);
        JsonNode c3 = getJson(token, "/api/v1/commissions?entityId=" + main + "&invoiceId=" + inv3);
        assertThat(c3).hasSize(1);
        assertThat(c3.get(0).get("agentName").asString()).isEqualTo("Mary Wanjiku");
        assertThat(c3.get(0).get("payableNow").decimalValue()).isEqualByComparingTo("15000");
        assertThat(c3.get(0).get("businessLineName").asString()).isEqualTo("Software development");
        assertThat(getJson(token, "/api/v1/commissions/agreements?entityId=" + main + "&agentId="
                + agent2.get("id").asString()).get(0).get("status").asString()).isEqualTo("ENDED");
        // The next invoice for the customer earns nothing more under the one-off.
        String inv4 = postInvoice(token, Map.of("entityId", main, "customerId", kr, "businessLineId", software,
                "lines", List.of(line("Change request", "1", "1000", "B"))));
        assertThat(getJson(token, "/api/v1/commissions?entityId=" + main + "&invoiceId=" + inv4)).isEmpty();

        // Ending the recurring agreement stops commission on later invoices.
        send(token, "POST", "/api/v1/commissions/agreements/" + agreement.get("id").asString() + "/end",
                Map.of("endDate", "2001-01-01"), 200);
        String inv5 = postInvoice(token, Map.of("entityId", main, "customerId", kr, "businessLineId", cabling,
                "lines", List.of(line("Cabling block C", "1", "1000", "B"))));
        assertThat(getJson(token, "/api/v1/commissions?entityId=" + main + "&invoiceId=" + inv5)).isEmpty();

        // Read-only users do not see commissions.
        String viewer = viewerToken(tenant);
        mvc.perform(get("/api/v1/commissions?entityId=" + main).header("Authorization", bearer(viewer)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/documents/commission-statements/" + agentId + ".pdf?entityId=" + main)
                .header("Authorization", bearer(viewer)))
                .andExpect(status().isForbidden());
    }
}
