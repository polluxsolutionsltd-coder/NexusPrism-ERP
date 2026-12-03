package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class TendersAndProjectsTest extends ApiTestSupport {

    private static Map<String, Object> line(String description, String qty, String price) {
        return Map.of("description", description, "quantity", qty, "unitPrice", price, "taxCode", "B");
    }

    private UUID customer(String token, String code) throws Exception {
        JsonNode c = postJson(token, "/api/v1/sales/customers", Map.of(
                "code", code, "name", code + " Authority", "currency", "KES", "paymentTermsDays", 30));
        return UUID.fromString(c.get("id").asString());
    }

    private static Map<String, Object> map(Object... kv) {
        var m = new HashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void aLostTenderKeepsTheStageReachedAndWhy() throws Exception {
        Tenant tenant = provisionTenant("tenders");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");

        // The buyer need not be a customer yet.
        JsonNode t = postJson(token, "/api/v1/tenders", Map.of(
                "entityId", main, "title", "Data centre cooling upgrade", "tenderRef", "KPA/045/2026",
                "buyerName", "Kenya Ports Authority", "closingDate", "2026-12-20", "bidAmount", "4500000"));
        String id = t.at("/tender/id").asString();
        assertThat(t.at("/tender/number").asString()).isEqualTo("TND-000001");
        assertThat(t.at("/tender/stage").asString()).isEqualTo("OPPORTUNITY");
        assertThat(t.at("/tender/buyer").asString()).isEqualTo("Kenya Ports Authority");

        for (String stage : List.of("BID_DECISION", "PREPARATION", "SUBMITTED", "EVALUATION")) {
            send(token, "POST", "/api/v1/tenders/" + id + "/stage", Map.of("stage", stage), 200);
        }
        // A result other than won needs a reason.
        send(token, "POST", "/api/v1/tenders/" + id + "/result", Map.of("status", "LOST"), 422);
        JsonNode lost = send(token, "POST", "/api/v1/tenders/" + id + "/result", Map.of(
                "status", "LOST", "reason", "PRICE", "notes", "Winner was 12% cheaper",
                "winningBidder", "Cool Air Ltd", "winningAmount", "3960000"), 200);
        assertThat(lost.at("/tender/status").asString()).isEqualTo("LOST");
        assertThat(lost.at("/tender/stage").asString()).isEqualTo("EVALUATION");
        assertThat(lost.at("/tender/outcomeReason").asString()).isEqualTo("PRICE");
        assertThat(lost.at("/tender/outcomeNotes").asString()).isEqualTo("Winner was 12% cheaper");
        // Created, four stage moves and the result, newest first.
        assertThat(lost.get("events")).hasSize(6);
        assertThat(lost.at("/events/0/kind").asString()).isEqualTo("RESULT");

        // A closed tender does not move.
        send(token, "POST", "/api/v1/tenders/" + id + "/stage", Map.of("stage", "AWARD"), 409);

        JsonNode summary = getJson(token, "/api/v1/tenders/summary?entityId=" + main);
        assertThat(summary.at("/lostByStage/0/key").asString()).isEqualTo("EVALUATION");
        assertThat(summary.at("/lostByReason/0/key").asString()).isEqualTo("PRICE");
        assertThat(summary.get("winRate").decimalValue()).isEqualByComparingTo("0");

        // Reopening (e.g. re-advertised) clears the result.
        JsonNode reopened = send(token, "POST", "/api/v1/tenders/" + id + "/reopen", Map.of("note", "Re-advertised"), 200);
        assertThat(reopened.at("/tender/status").asString()).isEqualTo("OPEN");
        assertThat(reopened.at("/tender/outcomeReason").isNull()).isTrue();
    }

    @Test
    void aWonTenderBecomesAProjectThatCollectsItsDocuments() throws Exception {
        Tenant tenant = provisionTenant("projects");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID kpa = customer(token, "KPA");

        // The bid is priced on a quotation.
        JsonNode quote = postJson(token, "/api/v1/sales/quotations", Map.of(
                "entityId", main, "customerId", kpa, "lines", List.of(line("Cabling, phase 1", "1", "1000000"))));
        String quoteId = quote.at("/header/id").asString();
        JsonNode t = postJson(token, "/api/v1/tenders", Map.of(
                "entityId", main, "title", "Port structured cabling", "customerId", kpa, "quotationId", quoteId,
                "bidAmount", "1160000"));
        String tenderId = t.at("/tender/id").asString();
        assertThat(t.at("/tender/quotationNumber").asString()).isEqualTo("QUO-000001");

        JsonNode won = send(token, "POST", "/api/v1/tenders/" + tenderId + "/result", Map.of(
                "status", "WON", "project", Map.of("budget", "700000", "supportUntil", "2028-12-31")), 200);
        assertThat(won.at("/tender/status").asString()).isEqualTo("WON");
        assertThat(won.at("/tender/stage").asString()).isEqualTo("AWARD");
        String projectId = won.at("/tender/projectId").asString();
        assertThat(won.at("/tender/projectNumber").asString()).isEqualTo("PRJ-000001");
        // Won tenders stay won.
        send(token, "POST", "/api/v1/tenders/" + tenderId + "/reopen", null, 409);

        JsonNode project = getJson(token, "/api/v1/projects/" + projectId);
        assertThat(project.at("/project/origin").asString()).isEqualTo("TENDER");
        assertThat(project.at("/project/stage").asString()).isEqualTo("DESIGN");
        assertThat(project.at("/project/contractValue").decimalValue()).isEqualByComparingTo("1160000");
        // The tender's quotation moved onto the project.
        assertThat(project.at("/documents/0/type").asString()).isEqualTo("QUOTATION");
        assertThat(project.at("/documents/0/status").asString()).isEqualTo("ACCEPTED");
        assertThat(project.at("/financials/quoted").decimalValue()).isEqualByComparingTo("1000000");

        // The invoice made from the quotation, and its credit note, belong to the project.
        String invoiceId = postJson(token, "/api/v1/sales/quotations/" + quoteId + "/invoice", null)
                .at("/header/id").asString();
        assertThat(getJson(token, "/api/v1/sales/invoices/" + invoiceId).at("/header/projectNumber").asString())
                .isEqualTo("PRJ-000001");
        send(token, "POST", "/api/v1/sales/invoices/" + invoiceId + "/post", null, 200);
        send(token, "POST", "/api/v1/sales/invoices/" + invoiceId + "/credit-note", Map.of(
                "reason", "Snag", "lines", List.of(line("Snag credit", "1", "100000"))), 201);

        // A purchase order on the project, billed in part.
        JsonNode supplier = postJson(token, "/api/v1/purchasing/suppliers", Map.of(
                "code", "CABLES", "name", "Cable Supplies Ltd", "currency", "KES"));
        JsonNode po = postJson(token, "/api/v1/purchasing/orders", map(
                "entityId", main, "supplierId", supplier.get("id").asString(), "projectId", projectId,
                "lines", List.of(line("Cat6A cable", "10", "30000"))));
        String poId = po.at("/header/id").asString();
        assertThat(po.at("/header/projectId").asString()).isEqualTo(projectId);
        send(token, "POST", "/api/v1/purchasing/orders/" + poId + "/approve", null, 200);
        JsonNode bill = postJson(token, "/api/v1/purchasing/orders/" + poId + "/bill", Map.of("supplierInvoiceNumber", "CS-1"));
        assertThat(bill.at("/header/projectId").asString()).isEqualTo(projectId);
        send(token, "POST", "/api/v1/purchasing/bills/" + bill.at("/header/id").asString() + "/post", null, 200);

        // A posted invoice raised without the project can be moved onto it afterwards.
        String other = postJson(token, "/api/v1/sales/invoices", Map.of(
                "entityId", main, "customerId", kpa, "lines", List.of(line("Extra outlets", "1", "50000"))))
                .at("/header/id").asString();
        send(token, "POST", "/api/v1/sales/invoices/" + other + "/post", null, 200);
        send(token, "POST", "/api/v1/projects/" + projectId + "/documents",
                Map.of("type", "INVOICE", "documentId", other), 200);

        JsonNode detail = getJson(token, "/api/v1/projects/" + projectId);
        JsonNode f = detail.get("financials");
        assertThat(f.get("invoiced").decimalValue()).isEqualByComparingTo("950000"); // 1,000,000 - 100,000 + 50,000
        assertThat(f.get("costs").decimalValue()).isEqualByComparingTo("300000");
        assertThat(f.get("margin").decimalValue()).isEqualByComparingTo("650000");
        assertThat(f.get("budgetLeft").decimalValue()).isEqualByComparingTo("400000");
        assertThat(f.get("commissionIncluded").asBoolean()).isTrue();
        // Quotation, invoice, credit note, PO, bill and the moved invoice.
        assertThat(detail.get("documents")).hasSize(6);

        send(token, "DELETE", "/api/v1/projects/" + projectId + "/documents/INVOICE/" + other, null, 200);
        assertThat(getJson(token, "/api/v1/projects/" + projectId).at("/financials/invoiced").decimalValue())
                .isEqualByComparingTo("900000");

        // Through implementation and handover to support.
        for (String stage : List.of("PROCUREMENT", "IMPLEMENTATION", "TESTING", "HANDOVER", "SUPPORT")) {
            send(token, "POST", "/api/v1/projects/" + projectId + "/stage", Map.of("stage", stage), 200);
        }
        JsonNode done = send(token, "POST", "/api/v1/projects/" + projectId + "/status",
                Map.of("status", "COMPLETED", "notes", "Support period ended"), 200);
        assertThat(done.at("/project/status").asString()).isEqualTo("COMPLETED");
        assertThat(done.at("/project/stage").asString()).isEqualTo("SUPPORT");
    }

    @Test
    void ideasRunFromProofOfConceptAndStopWithAReason() throws Exception {
        Tenant tenant = provisionTenant("prules");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID kr = customer(token, "KR");

        send(token, "POST", "/api/v1/projects", Map.of("entityId", main, "name", "Weighbridge", "origin", "CUSTOMER"), 422);
        JsonNode customerJob = postJson(token, "/api/v1/projects", Map.of(
                "entityId", main, "name", "Weighbridge", "origin", "CUSTOMER", "customerId", kr));
        assertThat(customerJob.at("/project/stage").asString()).isEqualTo("PROPOSAL");

        JsonNode idea = postJson(token, "/api/v1/projects", Map.of(
                "entityId", main, "name", "LoRa cargo seal prototype", "origin", "INTERNAL"));
        String id = idea.at("/project/id").asString();
        send(token, "POST", "/api/v1/projects/" + id + "/stage", Map.of("stage", "PROOF_OF_CONCEPT"), 200);
        send(token, "POST", "/api/v1/projects/" + id + "/stage", Map.of("stage", "PROTOTYPE", "note", "Board rev A"), 200);
        send(token, "POST", "/api/v1/projects/" + id + "/stage", Map.of("stage", "NOWHERE"), 422);

        // Stopping needs a reason, and keeps the stage reached.
        send(token, "POST", "/api/v1/projects/" + id + "/status", Map.of("status", "STOPPED"), 422);
        JsonNode stopped = send(token, "POST", "/api/v1/projects/" + id + "/status", Map.of(
                "status", "STOPPED", "reason", "NOT_FEASIBLE", "notes", "Battery life under 30 days"), 200);
        assertThat(stopped.at("/project/status").asString()).isEqualTo("STOPPED");
        assertThat(stopped.at("/project/stage").asString()).isEqualTo("PROTOTYPE");
        assertThat(stopped.at("/project/stopReason").asString()).isEqualTo("NOT_FEASIBLE");
        assertThat(stopped.at("/events/0/note").asString()).isEqualTo("Not feasible: Battery life under 30 days");
        send(token, "POST", "/api/v1/projects/" + id + "/stage", Map.of("stage", "PILOT"), 409);

        // A stopped project takes no new documents.
        send(token, "POST", "/api/v1/sales/quotations", map("entityId", main, "customerId", kr, "projectId", id,
                "lines", List.of(line("Seals", "1", "1000"))), 422);

        // Projects are per company, and viewers can read but not change them.
        String viewer = viewerToken(tenant);
        assertThat(getJson(viewer, "/api/v1/projects?entityId=" + main)).hasSize(2);
        JsonNode viewed = getJson(viewer, "/api/v1/projects/" + id);
        assertThat(viewed.at("/financials/commissionIncluded").asBoolean()).isFalse();
        send(viewer, "POST", "/api/v1/projects", Map.of("entityId", main, "name", "X", "origin", "INTERNAL"), 403);
        send(viewer, "POST", "/api/v1/tenders", Map.of("entityId", main, "title", "X", "buyerName", "Y"), 403);
    }

    @Test
    void amountsMayBeTypedWithThousandsSeparators() throws Exception {
        Tenant tenant = provisionTenant("amounts");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID telio = customer(token, "TELIO");

        JsonNode p = postJson(token, "/api/v1/projects", Map.of(
                "entityId", main, "name", "OCS Nairobi Remand pilot", "origin", "CUSTOMER", "customerId", telio,
                "startDate", "2026-11-26", "targetDate", "2027-03-31", "supportUntil", "2031-03-31",
                "contractValue", "13,136,040.65", "budget", "7,879,881"));
        assertThat(p.at("/project/contractValue").decimalValue()).isEqualByComparingTo("13136040.65");
        assertThat(p.at("/project/budget").decimalValue()).isEqualByComparingTo("7879881");

        // A value that is not a number says which field is wrong.
        JsonNode problem = send(token, "POST", "/api/v1/projects", Map.of(
                "entityId", main, "name", "X", "origin", "INTERNAL", "budget", "about 5m"), 400);
        assertThat(problem.get("detail").asString()).contains("budget");

        // The same applies to document lines.
        JsonNode invoice = postJson(token, "/api/v1/sales/invoices", Map.of(
                "entityId", main, "customerId", telio, "lines", List.of(line("Cabling", "1", "1,250,000"))));
        assertThat(invoice.at("/header/subtotal").decimalValue()).isEqualByComparingTo("1250000");
    }

    @Test
    void projectDetailsStayEditable() throws Exception {
        Tenant tenant = provisionTenant("pedit");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        UUID telio = customer(token, "TELIO");

        String id = postJson(token, "/api/v1/projects", Map.of(
                "entityId", main, "name", "Seal idea", "origin", "INTERNAL")).at("/project/id").asString();
        // Clicking the stage it is already at changes nothing and is not an error.
        send(token, "POST", "/api/v1/projects/" + id + "/stage", Map.of("stage", "IDEA"), 200);

        // The idea becomes a customer job, with its own quoted amount next to the contract value.
        JsonNode updated = send(token, "PUT", "/api/v1/projects/" + id, Map.of(
                "entityId", main, "name", "Cargo seals for Telio", "origin", "CUSTOMER", "customerId", telio,
                "quotedValue", "14,200,000", "contractValue", "13,136,040.65"), 200);
        assertThat(updated.at("/project/origin").asString()).isEqualTo("CUSTOMER");
        assertThat(updated.at("/project/quotedValue").decimalValue()).isEqualByComparingTo("14200000");
        assertThat(updated.at("/project/contractValue").decimalValue()).isEqualByComparingTo("13136040.65");
        send(token, "PUT", "/api/v1/projects/" + id, Map.of(
                "entityId", main, "name", "X", "origin", "TENDER", "customerId", telio), 422);
    }

    @Test
    void agentsCanBeEditedAfterTheyAreAdded() throws Exception {
        Tenant tenant = provisionTenant("agentedit");
        String token = loginAdmin(tenant);
        JsonNode agent = postJson(token, "/api/v1/commissions/agents", Map.of("supplier", Map.of(
                "code", "AG-KAMAU", "name", "John Kamau", "currency", "KES", "paymentTermsDays", 0)));
        String id = agent.get("id").asString();
        JsonNode edited = send(token, "PUT", "/api/v1/commissions/agents/" + id, Map.of(
                "name", "John K. Kamau", "kraPin", "a012345678z", "phone", "0722000000",
                "bankDetails", "M-PESA 0722000000", "notes", "Introduced Telio", "isActive", true), 200);
        assertThat(edited.get("name").asString()).isEqualTo("John K. Kamau");
        assertThat(edited.get("kraPin").asString()).isEqualTo("A012345678Z");
        assertThat(edited.get("bankDetails").asString()).isEqualTo("M-PESA 0722000000");
        assertThat(edited.get("notes").asString()).isEqualTo("Introduced Telio");
        // Deactivating alone leaves the details as they are.
        JsonNode off = send(token, "PUT", "/api/v1/commissions/agents/" + id,
                Map.of("notes", "Introduced Telio", "isActive", false), 200);
        assertThat(off.get("name").asString()).isEqualTo("John K. Kamau");
        assertThat(off.get("isActive").asBoolean()).isFalse();
    }
}
