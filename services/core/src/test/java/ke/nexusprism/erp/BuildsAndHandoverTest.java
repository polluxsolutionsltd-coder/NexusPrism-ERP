package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
import tools.jackson.databind.JsonNode;

class BuildsAndHandoverTest extends ApiTestSupport {

    private static String signaturePng() throws Exception {
        var img = new BufferedImage(300, 100, BufferedImage.TYPE_INT_ARGB);
        var g = img.createGraphics();
        g.setColor(Color.BLACK);
        g.setStroke(new BasicStroke(3));
        g.drawLine(10, 80, 90, 20);
        g.drawLine(90, 20, 160, 70);
        g.drawLine(160, 70, 280, 30);
        g.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
    }

    private String pdfText(String token, String path) throws Exception {
        byte[] body = mvc.perform(get(path).header("Authorization", bearer(token))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        var dir = java.nio.file.Path.of("build", "pdf-samples");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Files.write(dir.resolve(path.replaceAll(".*/documents/", "").replace('/', '-')), body);
        var reader = new PdfReader(body);
        try {
            var ex = new PdfTextExtractor(reader);
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i <= reader.getNumberOfPages(); i++) {
                sb.append(ex.getTextFromPage(i)).append('\n');
            }
            return sb.toString();
        } finally {
            reader.close();
        }
    }

    @Test
    void racksPortScheduleCertificatesAndSignedHandover() throws Exception {
        Tenant tenant = provisionTenant("build");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");
        String customer = postJson(token, "/api/v1/sales/customers", Map.of("code", "KRA", "name", "Revenue House",
                "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        String project = postJson(token, "/api/v1/projects", Map.of("entityId", main, "name", "Comms room fit-out",
                "origin", "CUSTOMER", "customerId", customer)).at("/project/id").asString();
        String b = "/api/v1/projects/" + project + "/build";

        // A comms room with 5 kW of power and 4 kW of cooling, and a 42U rack.
        JsonNode build = send(token, "POST", b + "/zones", Map.of("code", "cr1", "name", "Comms room 1",
                "powerCapacityKw", "5", "coolingCapacityKw", "4"), 200);
        String zone = build.at("/zones/0/id").asString();
        assertThat(build.at("/zones/0/code").asString()).isEqualTo("CR1");
        build = send(token, "POST", b + "/racks", Map.of("zoneId", zone, "code", "R01", "powerBudgetKw", "3"), 200);
        String rack = build.at("/racks/0/id").asString();

        // Equipment by U position; overlaps and overhangs are refused.
        send(token, "POST", b + "/racks/" + rack + "/items", Map.of("position", 40, "height", 2, "kind", "PATCH_PANEL",
                "label", "PP1 48-port", "ports", 48), 200);
        send(token, "POST", b + "/racks/" + rack + "/items", Map.of("position", 41, "label", "Clash"), 422);
        send(token, "POST", b + "/racks/" + rack + "/items", Map.of("position", 42, "height", 2, "label", "Too high"), 422);
        send(token, "POST", b + "/racks/" + rack + "/items", Map.of("position", 30, "height", 1, "kind", "SWITCH",
                "label", "Core switch", "powerWatts", 450), 200);
        build = send(token, "POST", b + "/racks/" + rack + "/items", Map.of("position", 1, "height", 3, "kind", "UPS",
                "label", "UPS 3kVA", "powerWatts", 4200), 200);
        assertThat(build.at("/racks/0/usedUnits").asInt()).isEqualTo(6);
        assertThat(build.at("/racks/0/loadKw").decimalValue()).isEqualByComparingTo("4.65");
        assertThat(build.at("/zones/0/loadKw").decimalValue()).isEqualByComparingTo("4.65");
        send(token, "PUT", b + "/racks/" + rack, Map.of("zoneId", zone, "code", "R01", "units", 40), 422);

        // Port schedule: 24 outlets in one go, then two installed.
        JsonNode links = send(token, "POST", b + "/links/range", Map.of("labelPrefix", "2A-", "from", 1, "to", 24,
                "rackId", rack, "panel", "PP1", "media", "CAT6A"), 200);
        assertThat(links.size()).isEqualTo(24);
        assertThat(links.get(0).get("label").asString()).isEqualTo("2A-01");
        String l1 = links.get(0).get("id").asString();
        String l2 = links.get(1).get("id").asString();
        send(token, "POST", b + "/links/status", Map.of("ids", List.of(l1, l2), "status", "INSTALLED"), 200);
        send(token, "POST", b + "/links/status", Map.of("ids", List.of(l1), "status", "PASSED"), 422);

        // A cable test certificate: one link passes, one fails on margin.
        String certs = "/api/v1/projects/" + project + "/certificates";
        JsonNode cert = postJson(token, certs, Map.of("kind", "CABLE_TEST", "title", "Cat6A permanent links, floor 2",
                "standard", "ISO/IEC 11801 Class EA", "instrument", "Fluke DSX-8000", "instrumentSerial", "1234567",
                "instrumentCalibratedUntil", "2027-06-30", "testedOn", "2026-12-01", "testedBy", "J. Mwangi",
                "results", List.of(Map.of("linkId", l1, "lengthM", "42.5", "marginDb", "3.1"),
                        Map.of("linkId", l2, "lengthM", "88.0", "marginDb", "-0.4"))));
        String certId = cert.at("/header/id").asString();
        assertThat(cert.at("/header/number").asString()).isEqualTo("CERT-000001");
        assertThat(cert.at("/results/1/passed").asBoolean()).isFalse();
        JsonNode issued = send(token, "POST", certs + "/" + certId + "/issue", null, 200);
        assertThat(issued.at("/header/result").asString()).isEqualTo("FAIL");
        send(token, "PUT", certs + "/" + certId, Map.of("kind", "CABLE_TEST", "title", "x", "testedOn", "2026-12-01",
                "testedBy", "x"), 422);
        JsonNode after = getJson(token, b + "/links");
        assertThat(after.get(0).get("status").asString()).isEqualTo("PASSED");
        assertThat(after.get(1).get("status").asString()).isEqualTo("FAILED");
        assertThat(after.get(0).get("certificateNumber").asString()).isEqualTo("CERT-000001");

        // A calibration certificate works out pass or fail from the tolerance.
        Map<String, Object> point = new HashMap<>(Map.of("point", "20 t", "reference", "20000", "asFound", "20060",
                "asLeft", "20010", "tolerance", "20", "unit", "kg"));
        JsonNode cal = postJson(token, certs, Map.of("kind", "CALIBRATION", "title", "Weighbridge calibration",
                "subject", "Weighbridge WB-2, 60 t", "testedOn", "2026-12-02", "testedBy", "M. Otieno",
                "results", List.of(point, Map.of("point", "40 t", "reference", "40000", "asLeft", "40030",
                        "tolerance", "20", "unit", "kg"))));
        assertThat(cal.at("/results/0/passed").asBoolean()).isTrue();
        assertThat(cal.at("/results/1/passed").asBoolean()).isFalse();
        String calId = cal.at("/header/id").asString();
        send(token, "POST", certs + "/" + calId + "/issue", null, 200);
        String calText = pdfText(token, "/api/v1/documents/certificates/" + calId + ".pdf");
        assertThat(calText).contains("CALIBRATION CERTIFICATE").contains("Weighbridge WB-2").contains("± 20 kg");

        // A draft certificate cannot go into a handover; issued ones can.
        String draft = postJson(token, certs, Map.of("kind", "COMMISSIONING", "title", "UPS commissioning",
                "testedOn", "2026-12-02", "testedBy", "x")).at("/header/id").asString();
        String hos = "/api/v1/projects/" + project + "/handovers";
        send(token, "POST", hos, Map.of("scope", "Comms room", "certificateIds", List.of(draft)), 422);
        JsonNode ho = postJson(token, hos, Map.of("scope", "Fit-out of comms room 1 with 24 Cat6A links",
                "snags", "Relabel 2A-02 after retest\nFit blanking panels", "warrantyUntil", "2027-12-01",
                "recipientName", "A. Kamau", "certificateIds", List.of(certId, calId)));
        String hoId = ho.at("/header/id").asString();
        assertThat(ho.at("/header/number").asString()).isEqualTo("HO-000001");
        assertThat(ho.get("certificates").size()).isEqualTo(2);

        // Signing needs a real PNG; once signed, the handover is locked.
        send(token, "POST", hos + "/" + hoId + "/sign", Map.of("recipientName", "A. Kamau",
                "signature", "data:image/png;base64,AAAA"), 422);
        JsonNode signed = send(token, "POST", hos + "/" + hoId + "/sign", Map.of("recipientName", "Alice Kamau",
                "recipientTitle", "ICT Manager", "signature", signaturePng()), 200);
        assertThat(signed.at("/header/status").asString()).isEqualTo("SIGNED");
        assertThat(signed.at("/header/hasSignature").asBoolean()).isTrue();
        send(token, "PUT", hos + "/" + hoId, Map.of("scope", "Changed"), 422);
        send(token, "DELETE", hos + "/" + hoId, null, 422);
        String text = pdfText(token, "/api/v1/documents/handovers/" + hoId + ".pdf");
        assertThat(text).contains("HANDOVER CERTIFICATE").contains("Alice Kamau, ICT Manager").contains("CERT-000001")
                .contains("Fit blanking panels");
        JsonNode events = getJson(token, "/api/v1/projects/" + project).get("events");
        assertThat(events.get(0).get("note").asString()).contains("signed by Alice Kamau");

        // Viewers read but cannot change the build.
        String viewer = viewerToken(tenant);
        getJson(viewer, b);
        send(viewer, "POST", b + "/zones", Map.of("code", "X", "name", "X"), 403);
    }
}
