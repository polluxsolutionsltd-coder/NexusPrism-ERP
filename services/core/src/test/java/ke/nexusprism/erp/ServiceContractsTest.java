package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class ServiceContractsTest extends ApiTestSupport {

    static String signaturePng() throws Exception {
        var img = new BufferedImage(300, 100, BufferedImage.TYPE_INT_ARGB);
        var g = img.createGraphics();
        g.setColor(Color.BLACK);
        g.setStroke(new BasicStroke(3));
        g.drawLine(10, 80, 90, 20);
        g.drawLine(90, 20, 280, 30);
        g.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
    }

    /** A customer project with a rack holding a switch and a UPS, three cable links, and a signed handover. */
    static Map<String, String> signedHandover(ApiTestSupport t, String token, UUID entity, String customerCode)
            throws Exception {
        String customer = t.postJson(token, "/api/v1/sales/customers", Map.of("code", customerCode,
                "name", "Bamburi Plant " + customerCode, "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        String project = t.postJson(token, "/api/v1/projects", Map.of("entityId", entity, "name", "Plant data centre",
                "origin", "CUSTOMER", "customerId", customer)).at("/project/id").asString();
        String b = "/api/v1/projects/" + project + "/build";
        String zone = t.send(token, "POST", b + "/zones", Map.of("code", "DH1", "name", "Data hall 1"), 200)
                .at("/zones/0/id").asString();
        String rack = t.send(token, "POST", b + "/racks", Map.of("zoneId", zone, "code", "R01"), 200)
                .at("/racks/0/id").asString();
        t.send(token, "POST", b + "/racks/" + rack + "/items", Map.of("position", 30, "kind", "SWITCH",
                "label", "Core switch"), 200);
        t.send(token, "POST", b + "/racks/" + rack + "/items", Map.of("position", 1, "height", 3, "kind", "UPS",
                "label", "UPS 3kVA"), 200);
        t.send(token, "POST", b + "/links/range", Map.of("labelPrefix", "A-", "from", 1, "to", 3, "rackId", rack,
                "media", "CAT6A"), 200);
        String hos = "/api/v1/projects/" + project + "/handovers";
        String ho = t.postJson(token, hos, Map.of("handoverDate", "2026-01-10", "scope", "Data hall 1",
                "warrantyUntil", "2027-01-09", "recipientName", "A. Kamau")).at("/header/id").asString();
        t.send(token, "POST", hos + "/" + ho + "/sign", Map.of("recipientName", "A. Kamau",
                "signature", signaturePng()), 200);
        return Map.of("customer", customer, "project", project, "handover", ho);
    }

    @Test
    void installedBaseFromHandoverAndContractBilling() throws Exception {
        Tenant tenant = provisionTenant("svc");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        Map<String, String> h = signedHandover(this, token, main, "BAMB");
        String customer = h.get("customer");

        // A draft handover cannot be pulled; a signed one adds the rack, its equipment and the cabling.
        String draft = postJson(token, "/api/v1/projects/" + h.get("project") + "/handovers",
                Map.of("scope", "More")).at("/header/id").asString();
        send(token, "POST", "/api/v1/service/assets/from-handover", Map.of("handoverId", draft), 422);
        JsonNode pulled = postJson(token, "/api/v1/service/assets/from-handover", Map.of("handoverId", h.get("handover")));
        assertThat(pulled.get("added").asInt()).isEqualTo(4);
        List<String> names = new ArrayList<>();
        pulled.get("assets").forEach(a -> names.add(a.get("name").asString() + "/" + a.get("category").asString()));
        assertThat(names).contains("Rack R01 (42U)/RACK", "Core switch/NETWORK", "UPS 3kVA/POWER",
                "Structured cabling: 3 links, 0 passed/CABLING");
        JsonNode first = pulled.at("/assets/0");
        assertThat(first.get("number").asString()).isEqualTo("AST-000001");
        assertThat(first.get("warrantyUntil").asString()).isEqualTo("2027-01-09");
        assertThat(first.get("handoverNumber").asString()).isEqualTo("HO-000001");
        JsonNode again = postJson(token, "/api/v1/service/assets/from-handover", Map.of("handoverId", h.get("handover")));
        assertThat(again.get("added").asInt()).isZero();
        assertThat(again.get("alreadyListed").asInt()).isEqualTo(4);

        // An asset added by hand.
        JsonNode wb = postJson(token, "/api/v1/service/assets", Map.of("entityId", main, "customerId", customer,
                "name", "Weighbridge WB-2", "category", "WEIGHING", "site", "Mombasa plant", "serial", "WB2-0099"))
                .get("asset");
        assertThat(wb.get("number").asString()).isEqualTo("AST-000005");
        send(token, "POST", "/api/v1/service/assets", Map.of("entityId", main, "customerId", customer,
                "name", "X", "category", "SPACESHIP"), 422);
        JsonNode assets = getJson(token, "/api/v1/service/assets?entityId=" + main + "&customerId=" + customer);
        assertThat(assets.size()).isEqualTo(5);
        List<String> ids = new ArrayList<>();
        assets.forEach(a -> ids.add(a.get("id").asString()));

        // A quarterly AMC from 15 January to the end of the year, covering all five.
        Map<String, Object> amc = new HashMap<>(Map.of("entityId", main, "customerId", customer,
                "title", "Data hall and weighbridge AMC", "kind", "AMC", "startDate", "2026-01-15",
                "endDate", "2026-12-31", "amount", "150,000", "frequency", "QUARTERLY", "pmVisitsPerYear", 4,
                "assetIds", ids));
        amc.put("sla", Map.of("responseCritical", 2, "resolveCritical", 8, "responseHigh", 4, "resolveHigh", 24,
                "responseNormal", 8, "resolveNormal", 72, "responseLow", 24, "resolveLow", 168));
        JsonNode contract = postJson(token, "/api/v1/service/contracts", amc).get("contract");
        String c = contract.get("id").asString();
        assertThat(contract.get("number").asString()).isEqualTo("SC-000001");
        assertThat(contract.get("assetCount").asInt()).isEqualTo(5);
        assertThat(contract.get("annualValue").decimalValue()).isEqualByComparingTo("600000");
        assertThat(contract.get("nextPeriodStart").asString()).isEqualTo("2026-01-15");
        assertThat(contract.get("nextPeriodEnd").asString()).isEqualTo("2026-04-14");
        JsonNode covered = getJson(token, "/api/v1/service/assets/" + wb.get("id").asString());
        assertThat(covered.at("/asset/contractNumbers").asString()).isEqualTo("SC-000001");
        Map<String, Object> bad = new HashMap<>(amc);
        bad.put("sla", Map.of("responseCritical", 9, "resolveCritical", 8, "responseHigh", 4, "resolveHigh", 24,
                "responseNormal", 8, "resolveNormal", 72, "responseLow", 24, "resolveLow", 168));
        send(token, "POST", "/api/v1/service/contracts", bad, 422);

        // The billing run on 20 July catches up three quarters on one draft invoice.
        JsonNode due = getJson(token, "/api/v1/service/contracts/billing/due?entityId=" + main + "&asOf=2026-07-20");
        assertThat(due.size()).isEqualTo(1);
        JsonNode run = send(token, "POST", "/api/v1/service/contracts/billing/run", Map.of("entityId", main,
                "asOf", "2026-07-20", "invoiceDate", "2026-07-20"), 200);
        assertThat(run.get("invoiced").size()).isEqualTo(1);
        JsonNode inv = run.at("/invoiced/0");
        assertThat(inv.get("periods").asInt()).isEqualTo(3);
        assertThat(inv.get("amount").decimalValue()).isEqualByComparingTo("450000");
        assertThat(inv.get("periodEnd").asString()).isEqualTo("2026-10-14");
        JsonNode invoice = getJson(token, "/api/v1/sales/invoices/" + inv.get("invoiceId").asString());
        assertThat(invoice.at("/header/status").asString()).isEqualTo("DRAFT");
        assertThat(invoice.get("lines").size()).isEqualTo(3);
        assertThat(invoice.at("/header/subtotal").decimalValue()).isEqualByComparingTo("450000");
        assertThat(getJson(token, "/api/v1/service/contracts/billing/due?entityId=" + main + "&asOf=2026-07-20").size())
                .isZero();

        // Once billed, the start and frequency are fixed but the fee can change for later periods.
        Map<String, Object> change = new HashMap<>(amc);
        change.put("frequency", "MONTHLY");
        send(token, "PUT", "/api/v1/service/contracts/" + c, change, 422);
        change.put("frequency", "QUARTERLY");
        change.put("amount", "160000");
        change.put("amount", "150,000.00");
        send(token, "PUT", "/api/v1/service/contracts/" + c, change, 200);

        // The last period (15 Oct to 31 Dec) is charged for 78 of its 92 days.
        JsonNode last = postJson(token, "/api/v1/service/contracts/" + c + "/invoice", Map.of());
        assertThat(last.get("periodStart").asString()).isEqualTo("2026-10-15");
        assertThat(last.get("periodEnd").asString()).isEqualTo("2026-12-31");
        assertThat(last.get("amount").decimalValue()).isEqualByComparingTo("127173.91");
        send(token, "POST", "/api/v1/service/contracts/" + c + "/invoice", Map.of(), 422);

        // Cancelling that draft frees the period again.
        send(token, "POST", "/api/v1/sales/invoices/" + last.get("invoiceId").asString() + "/cancel", Map.of(), 200);
        JsonNode detail = getJson(token, "/api/v1/service/contracts/" + c);
        assertThat(detail.at("/contract/nextPeriodStart").asString()).isEqualTo("2026-10-15");
        assertThat(detail.at("/contract/invoicedToDate").decimalValue()).isEqualByComparingTo("450000");
        assertThat(detail.get("billings").size()).isEqualTo(4);

        // An invoiced contract cannot be deleted, nor an asset on a contract.
        send(token, "DELETE", "/api/v1/service/contracts/" + c, null, 422);
        send(token, "DELETE", "/api/v1/service/assets/" + wb.get("id").asString(), null, 422);

        // Renewal: same terms and assets for the next year.
        JsonNode renewed = postJson(token, "/api/v1/service/contracts/" + c + "/renew", Map.of()).get("contract");
        assertThat(renewed.get("number").asString()).isEqualTo("SC-000002");
        assertThat(renewed.get("startDate").asString()).isEqualTo("2027-01-01");
        assertThat(renewed.get("endDate").asString()).isEqualTo("2027-12-17");
        assertThat(renewed.get("assetCount").asInt()).isEqualTo(5);
        assertThat(renewed.get("renewedFromNumber").asString()).isEqualTo("SC-000001");
        assertThat(renewed.get("state").asString()).isEqualTo("NOT_STARTED");
        send(token, "POST", "/api/v1/service/contracts/" + c + "/renew", Map.of(), 422);

        // Suspended contracts are not billed; cancelled ones cannot come back.
        String rc = renewed.get("id").asString();
        send(token, "POST", "/api/v1/service/contracts/" + rc + "/status", Map.of("status", "SUSPENDED"), 200);
        send(token, "POST", "/api/v1/service/contracts/" + rc + "/invoice", Map.of(), 422);
        send(token, "POST", "/api/v1/service/contracts/" + rc + "/status", Map.of("status", "CANCELLED"), 200);
        send(token, "POST", "/api/v1/service/contracts/" + rc + "/status", Map.of("status", "ACTIVE"), 422);

        // A contract with no end date runs until cancelled.
        JsonNode open = postJson(token, "/api/v1/service/contracts", Map.of("entityId", main, "customerId", customer,
                "title", "Hosting", "kind", "SAAS", "startDate", "2026-01-01", "amount", "10000")).get("contract");
        assertThat(open.get("endsSoon").asBoolean()).isFalse();
        assertThat(getJson(token, "/api/v1/service/contracts?entityId=" + main).size()).isEqualTo(3);

        // Viewers read the installed base and contracts but cannot change them.
        String viewer = viewerToken(tenant);
        getJson(viewer, "/api/v1/service/contracts?entityId=" + main);
        getJson(viewer, "/api/v1/service/assets?entityId=" + main);
        send(viewer, "POST", "/api/v1/service/assets", Map.of("entityId", main, "customerId", customer, "name", "X"), 403);
        send(viewer, "POST", "/api/v1/service/contracts/" + c + "/invoice", Map.of(), 403);
    }
}
