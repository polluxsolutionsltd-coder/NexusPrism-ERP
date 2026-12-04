package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

class AttachmentsTest extends ApiTestSupport {

    private JsonNode upload(String token, String query, byte[] data, int expected) throws Exception {
        var result = mvc.perform(post(java.net.URI.create("/api/v1/attachments?" + query)).header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_OCTET_STREAM).content(data))
                .andExpect(status().is(expected))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        return body.isBlank() ? null : json.readTree(body);
    }

    private static byte[] pdf() {
        return "%PDF-1.4\n% architecture design\n%%EOF".getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    void filesPreparedElsewhereCanBeKeptOnAProjectStage() throws Exception {
        Tenant tenant = provisionTenant("attach");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        JsonNode project = postJson(token, "/api/v1/projects", Map.of(
                "entityId", main, "name", "Data centre for Acme", "origin", "INTERNAL"));
        String projectId = project.at("/project/id").asString();

        // The architecture design goes under Design; the title defaults to the file name.
        JsonNode design = upload(token, "recordType=PROJECT&recordId=" + projectId
                + "&fileName=Acme%20DC%20architecture.pdf&category=DESIGN&stage=DESIGN", pdf(), 201);
        assertThat(design.get("title").asString()).isEqualTo("Acme DC architecture");
        assertThat(design.get("fileName").asString()).isEqualTo("Acme DC architecture.pdf");
        assertThat(design.get("contentType").asString()).isEqualTo("application/pdf");
        assertThat(design.get("stage").asString()).isEqualTo("DESIGN");
        assertThat(design.get("sizeBytes").asLong()).isEqualTo(pdf().length);

        // A Word proposal under Scoping and proposal, with a folder path the browser may send.
        JsonNode proposal = upload(token, "recordType=PROJECT&recordId=" + projectId
                + "&fileName=C:%5Cdocs%5CProposal%20v2.docx&title=Proposal%20v2&category=PROPOSAL&stage=PROPOSAL",
                "word".getBytes(), 201);
        assertThat(proposal.get("fileName").asString()).isEqualTo("Proposal v2.docx");

        // Unknown stages and kinds are refused; an empty file too.
        upload(token, "recordType=PROJECT&recordId=" + projectId + "&fileName=a.pdf&stage=PAINTING", pdf(), 422);
        upload(token, "recordType=PROJECT&recordId=" + projectId + "&fileName=a.pdf&category=SECRET", pdf(), 422);
        upload(token, "recordType=PROJECT&recordId=" + projectId + "&fileName=a.pdf", new byte[0], 422);
        upload(token, "recordType=PROJECT&recordId=" + UUID.randomUUID() + "&fileName=a.pdf", pdf(), 404);

        JsonNode list = getJson(token, "/api/v1/attachments?recordType=PROJECT&recordId=" + projectId);
        assertThat(list).hasSize(2);

        // The PDF opens in the browser; the Word file only downloads, never as part of the app.
        var shown = mvc.perform(get("/api/v1/attachments/" + design.get("id").asString() + "/file")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(shown.getContentType()).isEqualTo("application/pdf");
        assertThat(shown.getHeader("Content-Disposition")).startsWith("inline");
        assertThat(shown.getContentAsByteArray()).isEqualTo(pdf());
        var word = mvc.perform(get("/api/v1/attachments/" + proposal.get("id").asString() + "/file")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(word.getContentType()).isEqualTo("application/octet-stream");
        assertThat(word.getHeader("Content-Disposition")).startsWith("attachment").contains("Proposal v2.docx");

        // Moving a file to another stage and renaming it.
        var change = new HashMap<String, Object>();
        change.put("title", "Proposal v2 (signed)");
        change.put("category", "PROPOSAL");
        change.put("stage", "DESIGN");
        change.put("notes", "Signed by Acme");
        JsonNode changed = send(token, "PUT", "/api/v1/attachments/" + proposal.get("id").asString(), change, 200);
        assertThat(changed.get("stage").asString()).isEqualTo("DESIGN");
        assertThat(changed.get("notes").asString()).isEqualTo("Signed by Acme");

        // A viewer can see and open files but not add or remove them.
        String viewer = viewerToken(tenant);
        assertThat(getJson(viewer, "/api/v1/attachments?recordType=PROJECT&recordId=" + projectId)).hasSize(2);
        upload(viewer, "recordType=PROJECT&recordId=" + projectId + "&fileName=a.pdf", pdf(), 403);
        send(viewer, "DELETE", "/api/v1/attachments/" + design.get("id").asString(), null, 403);

        send(token, "DELETE", "/api/v1/attachments/" + design.get("id").asString(), null, 204);
        assertThat(getJson(token, "/api/v1/attachments?recordType=PROJECT&recordId=" + projectId)).hasSize(1);

        // Another organisation cannot see or open the files.
        Tenant other = provisionTenant("attach-other");
        String otherToken = loginAdmin(other);
        assertThat(getJson(otherToken, "/api/v1/attachments?recordType=PROJECT&recordId=" + projectId)).isEmpty();
        mvc.perform(get("/api/v1/attachments/" + proposal.get("id").asString() + "/file")
                        .header("Authorization", bearer(otherToken)))
                .andExpect(status().isNotFound());
        upload(otherToken, "recordType=PROJECT&recordId=" + projectId + "&fileName=a.pdf", pdf(), 404);
    }

    @Test
    void tendersAndCustomersTakeFilesToo() throws Exception {
        Tenant tenant = provisionTenant("attach-t");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        JsonNode tender = postJson(token, "/api/v1/tenders", Map.of(
                "entityId", main, "title", "Cooling upgrade", "buyerName", "Kenya Ports Authority"));
        String tenderId = tender.at("/tender/id").asString();
        JsonNode doc = upload(token, "recordType=TENDER&recordId=" + tenderId
                + "&fileName=tender-document.pdf&category=SPECIFICATION&stage=DOCUMENTS", pdf(), 201);
        assertThat(doc.get("stage").asString()).isEqualTo("DOCUMENTS");
        // Project stages are not tender stages.
        upload(token, "recordType=TENDER&recordId=" + tenderId + "&fileName=a.pdf&stage=DESIGN", pdf(), 422);

        JsonNode customer = postJson(token, "/api/v1/sales/customers", Map.of(
                "code", "ACME", "name", "Acme Ltd", "currency", "KES", "paymentTermsDays", 30));
        String customerId = customer.get("id").asString();
        JsonNode contract = upload(token, "recordType=CUSTOMER&recordId=" + customerId
                + "&fileName=framework-agreement.pdf&category=CONTRACT", pdf(), 201);
        assertThat(contract.get("stage").isNull()).isTrue();
        // KYC documents on the customer; award documents on the tender.
        upload(token, "recordType=CUSTOMER&recordId=" + customerId
                + "&fileName=kra-pin.pdf&category=KYC_KRA_PIN", pdf(), 201);
        upload(token, "recordType=TENDER&recordId=" + tenderId
                + "&fileName=award.pdf&category=AWARD_LETTER&stage=AWARD", pdf(), 201);
        upload(token, "recordType=TENDER&recordId=" + tenderId
                + "&fileName=bond.pdf&category=PERFORMANCE_GUARANTEE", pdf(), 201);
        assertThat(getJson(token, "/api/v1/attachments?recordType=CUSTOMER&recordId=" + customerId)).hasSize(2);
        // Customers have no stages.
        upload(token, "recordType=CUSTOMER&recordId=" + customerId + "&fileName=a.pdf&stage=DESIGN", pdf(), 422);
        upload(token, "recordType=WAREHOUSE&recordId=" + customerId + "&fileName=a.pdf", pdf(), 422);
    }
}
