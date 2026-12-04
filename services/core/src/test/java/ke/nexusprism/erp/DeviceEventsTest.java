package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

class DeviceEventsTest extends ApiTestSupport {

    private static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");

    private JsonNode ingest(String key, List<Map<String, Object>> events, int expected) throws Exception {
        var request = post("/api/v1/ingest/events").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("events", events)));
        if (key != null) {
            request = request.header("X-Api-Key", key);
        }
        var result = mvc.perform(request).andExpect(status().is(expected)).andReturn();
        String body = result.getResponse().getContentAsString();
        return body.isBlank() ? null : json.readTree(body);
    }

    private static Map<String, Object> event(String id, String device, String kind, String severity, String code,
            OffsetDateTime at) {
        Map<String, Object> e = new HashMap<>();
        if (id != null) {
            e.put("externalId", id);
        }
        e.put("deviceId", device);
        e.put("kind", kind);
        if (severity != null) {
            e.put("severity", severity);
        }
        if (code != null) {
            e.put("code", code);
            e.put("message", "Load cell " + code);
        }
        e.put("occurredAt", at.toString());
        return e;
    }

    private static Map<String, Object> usage(String id, String device, int count, OffsetDateTime at) {
        Map<String, Object> e = event(id, device, "USAGE", null, null, at);
        e.put("metric", "weighings");
        e.put("value", count);
        return e;
    }

    @Test
    void platformsReportFaultsThatOpenTicketsAndUsageThatBills() throws Exception {
        Tenant tenant = provisionTenant("devices");
        String admin = loginAdmin(tenant);
        UUID main = entityId(admin, "MAIN");

        // An integration key for the JETTEX platform; the secret is shown once.
        JsonNode made = postJson(admin, "/api/v1/integrations/keys", Map.of("entityId", main, "name", "JETTEX"));
        String key = made.get("secret").asString();
        assertThat(key).matches("npk_[a-z0-9]{10}_[A-Za-z0-9]{32}");
        assertThat(key).startsWith("npk_" + made.at("/key/prefix").asString() + "_");
        JsonNode keys = getJson(admin, "/api/v1/integrations/keys?entityId=" + main);
        assertThat(keys.size()).isEqualTo(1);
        assertThat(keys.toString()).doesNotContain(key);
        String viewer = viewerToken(tenant);
        send(viewer, "GET", "/api/v1/integrations/keys?entityId=" + main, null, 403);

        // No key, a wrong key, or a user's token: refused.
        OffsetDateTime now = OffsetDateTime.now().withNano(0);
        var beat = List.of(event(null, "JTX-100", "HEARTBEAT", null, null, now));
        ingest(null, beat, 401);
        ingest(key.substring(0, key.length() - 1) + (key.endsWith("A") ? "B" : "A"), beat, 401);
        send(admin, "POST", "/api/v1/ingest/events", Map.of("events", beat), 401);

        String customer = postJson(admin, "/api/v1/sales/customers", Map.of("code", "MSA", "name", "Mombasa Millers",
                "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        String bridge = postJson(admin, "/api/v1/service/assets", Map.of("entityId", main, "customerId", customer,
                "name", "Weighbridge WB-1", "category", "WEIGHING", "site", "Changamwe")).at("/asset/id").asString();
        String bridge2 = postJson(admin, "/api/v1/service/assets", Map.of("entityId", main, "customerId", customer,
                "name", "Weighbridge WB-2", "category", "WEIGHING", "site", "Changamwe")).at("/asset/id").asString();
        JsonNode linked = send(admin, "PUT", "/api/v1/service/devices/link", Map.of("assetId", bridge,
                "deviceId", "JTX-100"), 200);
        assertThat(linked.get("deviceId").asString()).isEqualTo("JTX-100");
        assertThat(linked.get("silent").asBoolean()).isTrue();
        send(admin, "PUT", "/api/v1/service/devices/link", Map.of("assetId", bridge2, "deviceId", "JTX-100"), 409);
        send(admin, "PUT", "/api/v1/service/devices/link", Map.of("assetId", bridge2, "deviceId", "bad id!"), 422);

        // A batch, sent out of order: a critical fault, the same fault again, a recovery, a repeat,
        // a device not on any asset yet and one malformed event.
        OffsetDateTime t1 = now.minusMinutes(50);
        var fault = event("e1", "JTX-100", "FAULT", "CRITICAL", "LC3-DRIFT", t1);
        var again = event("e2", "JTX-100", "FAULT", "CRITICAL", "LC3-DRIFT", t1.plusMinutes(10));
        var recovered = event("e3", "JTX-100", "RECOVERY", null, null, t1.plusMinutes(40));
        var stranger = event("e4", "JTX-999", "HEALTH", "WARNING", "TEMP", t1);
        var broken = event("e5", "JTX-100", "EXPLODED", null, null, t1);
        JsonNode result = ingest(key, List.of(recovered, again, fault, fault, stranger, broken), 200);
        assertThat(result.get("accepted").asInt()).isEqualTo(3);
        assertThat(result.get("duplicates").asInt()).isEqualTo(1);
        assertThat(result.get("unknownDevices").asInt()).isEqualTo(1);
        assertThat(result.get("rejected").asInt()).isEqualTo(1);
        JsonNode outcomes = result.get("outcomes");
        assertThat(outcomes.get(2).get("message").asString()).isEqualTo("Opened a ticket");
        String ticketNumber = outcomes.get(2).get("ticketNumber").asString();
        assertThat(outcomes.get(1).get("ticketNumber").asString()).isEqualTo(ticketNumber);
        assertThat(outcomes.get(1).get("message").asString()).contains("last hour");
        assertThat(outcomes.get(0).get("message").asString()).contains("recovery");
        assertThat(outcomes.get(3).get("outcome").asString()).isEqualTo("DUPLICATE");
        assertThat(outcomes.get(5).get("message").asString()).contains("kind must be one of");

        // The ticket: from monitoring, critical, logged when the fault happened, not yet responded to.
        JsonNode tickets = getJson(admin, "/api/v1/service/tickets?entityId=" + main);
        assertThat(tickets.size()).isEqualTo(1);
        String ticketId = tickets.get(0).get("id").asString();
        JsonNode ticket = getJson(admin, "/api/v1/service/tickets/" + ticketId);
        assertThat(ticket.at("/ticket/number").asString()).isEqualTo(ticketNumber);
        assertThat(ticket.at("/ticket/channel").asString()).isEqualTo("MONITORING");
        assertThat(ticket.at("/ticket/priority").asString()).isEqualTo("CRITICAL");
        assertThat(ticket.at("/ticket/assetId").asString()).isEqualTo(bridge);
        assertThat(ticket.at("/ticket/subject").asString()).isEqualTo("Device fault: LC3-DRIFT on Weighbridge WB-1");
        assertThat(OffsetDateTime.parse(ticket.at("/ticket/openedAt").asString()).toInstant()).isEqualTo(t1.toInstant());
        assertThat(ticket.at("/ticket/firstResponseAt").isNull()).isTrue();
        assertThat(ticket.at("/updates/0/note").asString()).startsWith("Device reported it has recovered");

        // The device list: healthy again, seen at the recovery, with the ticket still open for a person to close.
        JsonNode devices = getJson(admin, "/api/v1/service/devices?entityId=" + main);
        assertThat(devices.size()).isEqualTo(1);
        assertThat(devices.get(0).get("health").asString()).isEqualTo("OK");
        assertThat(devices.get(0).get("silent").asBoolean()).isFalse();
        assertThat(OffsetDateTime.parse(devices.get(0).get("lastSeenAt").asString()).toInstant())
                .isEqualTo(t1.plusMinutes(40).toInstant());
        assertThat(devices.get(0).get("openTicketNumber").asString()).isEqualTo(ticketNumber);
        assertThat(devices.get(0).get("faultsLast7Days").asInt()).isEqualTo(2);
        // A late event from before the recovery does not overwrite the health.
        ingest(key, List.of(event("e6", "JTX-100", "HEALTH", "WARNING", "TEMP", t1.plusMinutes(5))), 200);
        assertThat(getJson(admin, "/api/v1/service/devices?entityId=" + main).get(0).get("health").asString())
                .isEqualTo("OK");

        // The stranger shows up as unknown until an asset is given its device id.
        JsonNode unknown = getJson(admin, "/api/v1/service/devices/unknown?entityId=" + main);
        assertThat(unknown.size()).isEqualTo(1);
        assertThat(unknown.get(0).get("deviceId").asString()).isEqualTo("JTX-999");
        send(viewer, "PUT", "/api/v1/service/devices/link", Map.of("assetId", bridge2,
                "deviceId", "JTX-999"), 403);
        JsonNode second = send(admin, "PUT", "/api/v1/service/devices/link", Map.of("assetId", bridge2,
                "deviceId", "JTX-999"), 200);
        assertThat(second.get("health").asString()).isEqualTo("WARNING");
        assertThat(getJson(admin, "/api/v1/service/devices/unknown?entityId=" + main).size()).isZero();
        assertThat(getJson(admin, "/api/v1/service/devices/events?entityId=" + main + "&assetId=" + bridge2).size())
                .isEqualTo(1);
        assertThat(getJson(admin, "/api/v1/service/assets/" + bridge2).at("/asset/deviceId").asString())
                .isEqualTo("JTX-999");

        // A new fault while the ticket is still open goes on that ticket rather than a new one.
        var later = event("e7", "JTX-100", "FAULT", "WARNING", "LC1-ZERO", now.minusMinutes(1));
        assertThat(ingest(key, List.of(later), 200).at("/outcomes/0/ticketNumber").asString()).isEqualTo(ticketNumber);
        assertThat(getJson(admin, "/api/v1/service/tickets?entityId=" + main).size()).isEqualTo(1);

        // ---- usage billing ----------------------------------------------------------------
        // A monthly contract from three months ago: 1,000 weighings a month included, then KES 50 each.
        LocalDate today = LocalDate.now(NAIROBI);
        LocalDate start = today.withDayOfMonth(1).minusMonths(3);
        Map<String, Object> contract = new HashMap<>(Map.of("entityId", main, "customerId", customer,
                "title", "Weighbridge support", "kind", "SUPPORT", "startDate", start.toString(), "amount", "20,000",
                "frequency", "MONTHLY", "assetIds", List.of(bridge, bridge2), "usageMetric", "weighings"));
        contract.put("usageIncluded", "1,000");
        contract.put("usageRate", "50");
        Map<String, Object> noRate = new HashMap<>(contract);
        noRate.remove("usageRate");
        send(admin, "POST", "/api/v1/service/contracts", noRate, 422);
        JsonNode sc = postJson(admin, "/api/v1/service/contracts", contract).get("contract");
        assertThat(sc.get("usageMetric").asString()).isEqualTo("weighings");
        String contractId = sc.get("id").asString();

        // Usage starts two months ago: 500 then (within the allowance), 1,200 last month over both
        // bridges, 300 so far this month. Heartbeats with other metrics do not count.
        OffsetDateTime twoAgo = start.plusMonths(1).plusDays(14).atTime(12, 0).atZone(NAIROBI).toOffsetDateTime();
        OffsetDateTime lastMonth = start.plusMonths(2).plusDays(14).atTime(12, 0).atZone(NAIROBI).toOffsetDateTime();
        OffsetDateTime thisMonth = today.atStartOfDay(NAIROBI).toOffsetDateTime().plusMinutes(1);
        var other = usage("u5", "JTX-100", 999, lastMonth);
        other.put("metric", "tonnes");
        JsonNode usageResult = ingest(key, List.of(usage("u1", "JTX-100", 500, twoAgo),
                usage("u2", "JTX-100", 700, lastMonth), usage("u3", "JTX-999", 500, lastMonth),
                usage("u4", "JTX-100", 300, thisMonth), other), 200);
        assertThat(usageResult.get("accepted").asInt()).isEqualTo(5);

        JsonNode unbilled = getJson(admin, "/api/v1/service/usage?entityId=" + main);
        assertThat(unbilled.size()).isEqualTo(3);
        assertThat(unbilled.get(2).get("ended").asBoolean()).isFalse();
        assertThat(unbilled.get(2).get("quantity").decimalValue()).isEqualByComparingTo("300");
        assertThat(unbilled.get(1).get("amount").decimalValue()).isEqualByComparingTo("10000");

        send(viewer, "POST", "/api/v1/service/usage/run", Map.of("entityId", main), 403);
        JsonNode run = send(admin, "POST", "/api/v1/service/usage/run", Map.of("entityId", main), 200);
        assertThat(run.get("invoiced").size()).isEqualTo(1);
        assertThat(run.get("periodsWithinAllowance").asInt()).isEqualTo(1);
        assertThat(run.at("/invoiced/0/amount").decimalValue()).isEqualByComparingTo("10000");
        JsonNode invoice = getJson(admin, "/api/v1/sales/invoices/" + run.at("/invoiced/0/invoiceId").asString());
        assertThat(invoice.at("/header/status").asString()).isEqualTo("DRAFT");
        assertThat(invoice.get("lines").size()).isEqualTo(1);
        assertThat(invoice.at("/lines/0/quantity").decimalValue()).isEqualByComparingTo("200");
        assertThat(invoice.at("/lines/0/description").asString()).contains("1200 weighings, 1000 included");
        assertThat(invoice.at("/header/subtotal").decimalValue()).isEqualByComparingTo("10000");

        // Billed periods are not billed again; this month waits until it ends.
        JsonNode rerun = send(admin, "POST", "/api/v1/service/usage/run", Map.of("entityId", main), 200);
        assertThat(rerun.get("invoiced").size()).isZero();
        assertThat(rerun.get("periodsWithinAllowance").asInt()).isZero();
        assertThat(getJson(admin, "/api/v1/service/usage?entityId=" + main).size()).isEqualTo(1);
        JsonNode detail = getJson(admin, "/api/v1/service/contracts/" + contractId);
        List<String> billedAmounts = new ArrayList<>();
        detail.get("usageBillings").forEach(b -> billedAmounts.add(b.get("amount").decimalValue().stripTrailingZeros()
                .toPlainString()));
        assertThat(billedAmounts).containsExactly("10000", "0");

        // If the draft invoice is cancelled, the next run bills that period again.
        send(admin, "POST", "/api/v1/sales/invoices/" + run.at("/invoiced/0/invoiceId").asString() + "/cancel",
                Map.of(), 200);
        JsonNode again2 = send(admin, "POST", "/api/v1/service/usage/run", Map.of("entityId", main), 200);
        assertThat(again2.get("invoiced").size()).isEqualTo(1);
        assertThat(again2.at("/invoiced/0/amount").decimalValue()).isEqualByComparingTo("10000");

        // A revoked key stops working at once.
        send(admin, "POST", "/api/v1/integrations/keys/" + made.at("/key/id").asString() + "/revoke", null, 200);
        ingest(key, beat, 401);
    }
}
