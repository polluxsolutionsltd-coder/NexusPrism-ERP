package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

class FieldAppTest extends ApiTestSupport {

    private JsonNode upload(String token, String query, byte[] data, int expected) throws Exception {
        var result = mvc.perform(post(java.net.URI.create("/api/v1/attachments?" + query)).header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_OCTET_STREAM).content(data))
                .andExpect(status().is(expected))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        return body.isBlank() ? null : json.readTree(body);
    }

    private static Map<String, Object> action(String kind, String target, OffsetDateTime at, Map<String, Object> fields) {
        Map<String, Object> a = new HashMap<>(fields);
        a.put("clientId", UUID.randomUUID().toString());
        a.put("kind", kind);
        a.put("targetId", target);
        a.put("occurredAt", at.toString());
        return a;
    }

    @Test
    void techniciansWorkTheirJobsOfflineAndSyncOnce() throws Exception {
        Tenant tenant = provisionTenant("field");
        String admin = loginAdmin(tenant);
        UUID main = entityId(admin, "MAIN");

        // A technician with only the field technician role, linked to an employee record.
        String techEmail = "tech@" + tenant.slug() + ".test";
        String techUser = postJson(admin, "/api/v1/users", Map.of("email", techEmail, "fullName", "Otieno Tech",
                "password", "field-password-1", "roles", List.of("FIELD_TECHNICIAN"))).get("id").asString();
        String tech = login(tenant.slug(), techEmail, "field-password-1");
        String staff = postJson(admin, "/api/v1/hr/employees", Map.of("entityId", main, "code", "T01",
                "name", "Otieno Tech", "userId", techUser)).at("/employee/id").asString();
        String other = postJson(admin, "/api/v1/hr/employees", Map.of("entityId", main, "code", "T02",
                "name", "Someone Else")).at("/employee/id").asString();

        // Not linked to an employee yet in the field app's eyes? It is, so jobs load (none yet).
        JsonNode empty = getJson(tech, "/api/v1/field/jobs?entityId=" + main);
        assertThat(empty.at("/technician/name").asString()).isEqualTo("Otieno Tech");
        assertThat(empty.get("tickets").size()).isZero();
        // The field role does not open the office service screens.
        send(tech, "GET", "/api/v1/service/tickets?entityId=" + main, null, 403);

        String customer = postJson(admin, "/api/v1/sales/customers", Map.of("code", "KPA", "name", "Ports",
                "currency", "KES", "paymentTermsDays", 30, "phone", "+254700000001")).get("id").asString();
        String asset = postJson(admin, "/api/v1/service/assets", Map.of("entityId", main, "customerId", customer,
                "name", "Rail weighbridge", "category", "WEIGHING", "site", "Kipevu", "serial", "WB-77")).at("/asset/id").asString();
        OffsetDateTime opened = OffsetDateTime.now().minusHours(6).withNano(0);
        String mine = postJson(admin, "/api/v1/service/tickets", Map.of("entityId", main, "customerId", customer,
                "assetId", asset, "subject", "Reading zero", "priority", "HIGH", "assignedTo", staff,
                "openedAt", opened.toString())).at("/ticket/id").asString();
        String theirs = postJson(admin, "/api/v1/service/tickets", Map.of("entityId", main, "customerId", customer,
                "subject", "Not mine", "assignedTo", other)).at("/ticket/id").asString();
        String visit = postJson(admin, "/api/v1/service/maintenance/visits", Map.of("entityId", main, "assetId", asset,
                "kind", "CALIBRATION", "title", "Annual calibration", "scheduledFor", LocalDate.now().toString(),
                "assignedTo", staff)).get("id").asString();

        JsonNode jobs = getJson(tech, "/api/v1/field/jobs?entityId=" + main);
        assertThat(jobs.get("tickets").size()).isEqualTo(1);
        assertThat(jobs.at("/tickets/0/ticket/subject").asString()).isEqualTo("Reading zero");
        assertThat(jobs.at("/tickets/0/site/serial").asString()).isEqualTo("WB-77");
        assertThat(jobs.at("/tickets/0/site/customerPhone").asString()).isEqualTo("+254700000001");
        assertThat(jobs.get("visits").size()).isEqualTo(1);

        // Worked offline: started 3 h ago, resolved 1 h ago, calibration done; one action on someone else's ticket.
        OffsetDateTime started = OffsetDateTime.now().minusHours(3).withNano(0);
        OffsetDateTime resolved = OffsetDateTime.now().minusHours(1).withNano(0);
        var start = action("TICKET_UPDATE", mine, started, Map.of("note", "On site", "status", "IN_PROGRESS"));
        var resolve = action("TICKET_UPDATE", mine, resolved, Map.of("note", "Replaced load cell", "status", "RESOLVED",
                "hours", "2.5"));
        var calibrate = action("VISIT_COMPLETE", visit, resolved, Map.of("result", "PASS", "certificateRef", "CAL-9",
                "findings", "Within tolerance"));
        var notMine = action("TICKET_UPDATE", theirs, resolved, Map.of("note", "Hello"));
        var tooOld = action("TICKET_UPDATE", mine, OffsetDateTime.now().minusDays(20), Map.of("note", "Old"));
        // Sent out of order: the server applies them in the order they were done.
        JsonNode result = send(tech, "POST", "/api/v1/field/sync", Map.of("entityId", main,
                "actions", List.of(resolve, calibrate, start, notMine, tooOld)), 200);
        Map<String, JsonNode> byId = new HashMap<>();
        result.get("outcomes").forEach(o -> byId.put(o.get("clientId").asString(), o));
        assertThat(byId.get(start.get("clientId")).get("outcome").asString()).isEqualTo("APPLIED");
        assertThat(byId.get(resolve.get("clientId")).get("outcome").asString()).isEqualTo("APPLIED");
        assertThat(byId.get(calibrate.get("clientId")).get("outcome").asString()).isEqualTo("APPLIED");
        assertThat(byId.get(notMine.get("clientId")).get("outcome").asString()).isEqualTo("REJECTED");
        assertThat(byId.get(notMine.get("clientId")).get("message").asString()).contains("no longer assigned to you");
        assertThat(byId.get(tooOld.get("clientId")).get("outcome").asString()).isEqualTo("REJECTED");
        // Done jobs drop off the list.
        assertThat(result.at("/jobs/tickets").size()).isZero();
        assertThat(result.at("/jobs/visits").size()).isZero();

        // The ticket keeps the times the work was done, not when the phone got signal.
        JsonNode t = getJson(admin, "/api/v1/service/tickets/" + mine);
        assertThat(OffsetDateTime.parse(t.at("/ticket/firstResponseAt").asString()).toInstant()).isEqualTo(started.toInstant());
        assertThat(OffsetDateTime.parse(t.at("/ticket/resolvedAt").asString()).toInstant()).isEqualTo(resolved.toInstant());
        assertThat(t.at("/ticket/resolution").asString()).isEqualTo("Replaced load cell");
        assertThat(t.at("/ticket/hoursSpent").decimalValue()).isEqualByComparingTo("2.5");
        assertThat(t.at("/updates/1/fromField").asBoolean()).isTrue();
        JsonNode v = getJson(admin, "/api/v1/service/maintenance/visits/" + visit);
        assertThat(v.get("status").asString()).isEqualTo("DONE");
        assertThat(v.get("doneOn").asString()).isEqualTo(resolved.atZoneSameInstant(ZoneId.of("Africa/Nairobi")).toLocalDate().toString());
        assertThat(v.get("certificateRef").asString()).isEqualTo("CAL-9");

        // Sending the same queue again (the reply was lost) changes nothing.
        JsonNode again = send(tech, "POST", "/api/v1/field/sync", Map.of("entityId", main,
                "actions", List.of(start, resolve, calibrate)), 200);
        again.get("outcomes").forEach(o -> assertThat(o.get("outcome").asString()).isEqualTo("ALREADY_APPLIED"));
        assertThat(getJson(admin, "/api/v1/service/tickets/" + mine).get("updates").size())
                .isEqualTo(t.get("updates").size());

        // Photos go on the technician's own jobs, once even if sent twice; not on other people's.
        byte[] photo = "ÿØÿ fake jpeg".getBytes(StandardCharsets.ISO_8859_1);
        String q = "recordType=TICKET&recordId=" + mine + "&fileName=site.jpg&category=PHOTO";
        String first = upload(tech, q, photo, 201).get("id").asString();
        assertThat(upload(tech, q, photo, 201).get("id").asString()).isEqualTo(first);
        upload(tech, "recordType=TICKET&recordId=" + theirs + "&fileName=site.jpg&category=PHOTO", photo, 403);
        upload(tech, "recordType=MAINTENANCE_VISIT&recordId=" + visit + "&fileName=cert.jpg&category=PHOTO", photo, 201);
    }

    @Test
    void aSignInWithNoEmployeeRecordGetsNoJobs() throws Exception {
        Tenant tenant = provisionTenant("fieldnone");
        String admin = loginAdmin(tenant);
        UUID main = entityId(admin, "MAIN");
        JsonNode jobs = getJson(admin, "/api/v1/field/jobs?entityId=" + main);
        assertThat(jobs.get("technician").isNull()).isTrue();
        String viewer = viewerToken(tenant);
        send(viewer, "GET", "/api/v1/field/jobs?entityId=" + main, null, 403);
    }
}
