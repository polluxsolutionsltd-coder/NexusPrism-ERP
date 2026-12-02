package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

class EtimsTest extends ApiTestSupport {

    @Autowired
    JdbcClient jdbc;

    private String postedInvoice(String token, UUID entity, String customerCode) throws Exception {
        UUID customer = UUID.fromString(postJson(token, "/api/v1/sales/customers", Map.of(
                "code", customerCode, "name", customerCode + " Ltd", "kraPin", "P051234567X")).get("id").asString());
        String id = postJson(token, "/api/v1/sales/invoices", Map.of("entityId", entity, "customerId", customer,
                "lines", List.of(
                        Map.of("description", "Fibre backbone", "quantity", "2", "unitPrice", "50000", "taxCode", "B"),
                        Map.of("description", "Training", "quantity", "1", "unitPrice", "10000", "taxCode", "A"))))
                .at("/header/id").asString();
        send(token, "POST", "/api/v1/sales/invoices/" + id + "/post", null, 200);
        return id;
    }

    private JsonNode request(Tenant tenant, String invoiceId) throws Exception {
        String raw = TenantContext.callAs(tenant.id(), () -> jdbc.sql(
                        "SELECT request::text FROM etims_submissions WHERE invoice_id = CAST(:id AS uuid)")
                .param("id", invoiceId).query(String.class).single());
        return json.readTree(raw);
    }

    @Test
    void nothingIsSentWhileEtimsIsOff() throws Exception {
        Tenant tenant = provisionTenant("etoff");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        assertThat(getJson(token, "/api/v1/etims/settings?entityId=" + main).get("mode").asString()).isEqualTo("OFF");
        String invoice = postedInvoice(token, main, "OFFCUST");
        send(token, "GET", "/api/v1/etims/invoices/" + invoice, null, 404);
    }

    @Test
    void simulatorSignsInvoicesAndCreditNotes() throws Exception {
        Tenant tenant = provisionTenant("etsim");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");

        // A company without a KRA PIN cannot switch eTIMS on.
        UUID noPin = UUID.fromString(postJson(token, "/api/v1/legal-entities", Map.of(
                "code", "NOPIN", "name", "No PIN Ltd", "baseCurrency", "KES", "countryCode", "KE")).get("id").asString());
        send(token, "PUT", "/api/v1/etims/settings", Map.of("entityId", noPin, "mode", "SIMULATOR"), 422);

        send(token, "PUT", "/api/v1/etims/settings", Map.of("entityId", main, "mode", "SIMULATOR",
                "deviceSerial", "KRACU0100001"), 200);
        String invoice = postedInvoice(token, main, "SIMCUST");

        JsonNode s = getJson(token, "/api/v1/etims/invoices/" + invoice);
        assertThat(s.get("status").asString()).isEqualTo("SUBMITTED");
        assertThat(s.get("etimsNumber").asLong()).isEqualTo(1);
        assertThat(s.get("receiptSignature").asString()).hasSize(16);
        assertThat(s.get("mrcNumber").asString()).isEqualTo("SIMULATED");

        JsonNode req = request(tenant, invoice);
        assertThat(req.get("tin").asString()).isEqualTo("P000000000A");
        assertThat(req.get("rcptTyCd").asString()).isEqualTo("S");
        assertThat(req.get("taxblAmtB").decimalValue()).isEqualByComparingTo("100000");
        assertThat(req.get("taxAmtB").decimalValue()).isEqualByComparingTo("16000");
        assertThat(req.get("taxblAmtA").decimalValue()).isEqualByComparingTo("10000");
        assertThat(req.get("taxRtB").decimalValue()).isEqualByComparingTo("16");
        assertThat(req.get("totAmt").decimalValue()).isEqualByComparingTo("126000");
        assertThat(req.get("custTin").asString()).isEqualTo("P051234567X");
        assertThat(req.get("itemList").size()).isEqualTo(2);

        // A credit note is a refund receipt pointing at the original eTIMS number.
        String credit = send(token, "POST", "/api/v1/sales/invoices/" + invoice + "/credit-note",
                Map.of("reason", "Cancelled"), 201).at("/header/id").asString();
        JsonNode refund = request(tenant, credit);
        assertThat(refund.get("rcptTyCd").asString()).isEqualTo("R");
        assertThat(refund.get("orgInvcNo").asLong()).isEqualTo(1);
        assertThat(refund.get("invcNo").asLong()).isEqualTo(2);
        assertThat(getJson(token, "/api/v1/etims/invoices/" + credit).get("status").asString()).isEqualTo("SUBMITTED");

        // Settings never echo the communication key.
        assertThat(getJson(token, "/api/v1/etims/settings?entityId=" + main).has("cmcKey")).isFalse();
    }

    @Test
    void oscuFailuresAreQueuedAndCanBeResent() throws Exception {
        AtomicReference<String> reply = new AtomicReference<>("{\"resultCd\":\"999\",\"resultMsg\":\"Device not initialised\"}");
        AtomicReference<String> seenKey = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/etims/saveTrnsSalesOsdc", exchange -> {
            seenKey.set(exchange.getRequestHeaders().getFirst("cmcKey"));
            byte[] body = reply.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            Tenant tenant = provisionTenant("etoscu");
            String token = loginAdmin(tenant);
            UUID main = entityId(token, "MAIN");
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/etims";

            send(token, "PUT", "/api/v1/etims/settings", Map.of("entityId", main, "mode", "OSCU", "baseUrl", base), 422);
            send(token, "PUT", "/api/v1/etims/settings", Map.of("entityId", main, "mode", "OSCU", "baseUrl", base,
                    "cmcKey", "SECRET-CMC-KEY"), 200);

            // KRA refuses: the invoice is still posted, and the submission waits as FAILED.
            String invoice = postedInvoice(token, main, "OSCUCUST");
            assertThat(getJson(token, "/api/v1/sales/invoices/" + invoice).at("/header/status").asString()).isEqualTo("POSTED");
            JsonNode failed = getJson(token, "/api/v1/etims/invoices/" + invoice);
            assertThat(failed.get("status").asString()).isEqualTo("FAILED");
            assertThat(failed.get("lastError").asString()).contains("Device not initialised");
            assertThat(seenKey.get()).isEqualTo("SECRET-CMC-KEY");

            // KRA accepts on resend.
            reply.set("{\"resultCd\":\"000\",\"resultMsg\":\"It is succeeded\",\"data\":{\"rcptNo\":1,\"totRcptNo\":1,"
                    + "\"intrlData\":\"ABCDEFGHIJKLMNOPQRSTUVWXYZ\",\"rcptSign\":\"KRASIGN123456789\","
                    + "\"sdcId\":\"KRACU0100001\",\"mrcNo\":\"WIS00012345\"}}");
            JsonNode sent = send(token, "POST", "/api/v1/etims/submissions/" + failed.get("id").asString() + "/send", null, 200);
            assertThat(sent.get("status").asString()).isEqualTo("SUBMITTED");
            assertThat(sent.get("attempts").asInt()).isEqualTo(2);
            assertThat(sent.get("verificationUrl").asString())
                    .isEqualTo("https://etims.kra.go.ke/common/link/etims/receipt/indexEtimsReceiptData?Data=P000000000A00KRASIGN123456789");

            // A signed submission is final, even in the database.
            String id = sent.get("id").asString();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> TenantContext.callAs(tenant.id(), () -> jdbc.sql(
                            "UPDATE etims_submissions SET receipt_signature = 'X' WHERE id = CAST(:id AS uuid)")
                    .param("id", id).update())).hasStackTraceContaining("already signed");
        } finally {
            server.stop(0);
        }
    }
}
