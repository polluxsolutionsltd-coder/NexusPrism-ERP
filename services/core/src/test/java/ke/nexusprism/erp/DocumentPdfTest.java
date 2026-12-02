package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

class DocumentPdfTest extends ApiTestSupport {

    private static Map<String, Object> line(String description, String qty, String price, String tax) {
        return Map.of("description", description, "quantity", qty, "unitPrice", price, "taxCode", tax);
    }

    private byte[] pdf(String token, String path, boolean download) throws Exception {
        var result = mvc.perform(get(path + (download ? "?download=true" : "")).header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andReturn();
        var response = result.getResponse();
        assertThat(response.getContentType()).isEqualTo("application/pdf");
        assertThat(response.getHeader("Content-Disposition")).startsWith(download ? "attachment" : "inline")
                .contains(".pdf");
        byte[] body = response.getContentAsByteArray();
        assertThat(new String(body, 0, 5)).isEqualTo("%PDF-");
        // Keep a copy for eyeballing the layout: build/pdf-samples/<document>.pdf
        var dir = java.nio.file.Path.of("build", "pdf-samples");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Files.write(dir.resolve(path.replaceAll(".*/documents/", "").replace('/', '-')), body);
        return body;
    }

    private static String text(byte[] pdf) throws Exception {
        var reader = new PdfReader(pdf);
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

    private static int imageCount(byte[] pdf) throws Exception {
        return (int) new String(pdf, java.nio.charset.StandardCharsets.ISO_8859_1).lines()
                .filter(l -> l.contains("/Subtype/Image") || l.contains("/Subtype /Image")).count();
    }

    private byte[] logoFile() throws Exception {
        try (var in = new ClassPathResource("branding/pollux.jpg").getInputStream()) {
            return in.readAllBytes();
        }
    }

    @Test
    void companyProfileAndLogoAppearOnEveryDocument() throws Exception {
        Tenant tenant = provisionTenant("docs");
        String token = loginAdmin(tenant);
        UUID main = entityId(token, "MAIN");

        // Profile details.
        var profile = new HashMap<String, Object>();
        profile.put("name", "Docs Engineering Ltd");
        profile.put("taxPin", "p051234567x");
        profile.put("address", "Kiserian Road, Nairobi");
        profile.put("phone", "+254 700 000 000");
        profile.put("email", "accounts@docs.test");
        profile.put("paymentDetails", "KCB, account 1234567890");
        JsonNode updated = send(token, "PUT", "/api/v1/legal-entities/" + main, profile, 200);
        assertThat(updated.get("taxPin").asString()).isEqualTo("P051234567X");
        assertThat(updated.get("logoUpdatedAt").isNull()).isTrue();
        profile.put("email", "not-an-email");
        send(token, "PUT", "/api/v1/legal-entities/" + main, profile, 400);
        profile.put("email", "accounts@docs.test");

        // Logo upload: stored as a JPEG no larger than 900 x 400.
        mvc.perform(put("/api/v1/legal-entities/" + main + "/logo").header("Authorization", bearer(token))
                        .contentType(MediaType.IMAGE_PNG).content("not an image".getBytes()))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(put("/api/v1/legal-entities/" + main + "/logo").header("Authorization", bearer(token))
                        .contentType(MediaType.IMAGE_JPEG).content(logoFile()))
                .andExpect(status().isOk());
        assertThat(getJson(token, "/api/v1/legal-entities/" + main).get("logoUpdatedAt").isNull()).isFalse();
        byte[] stored = mvc.perform(get("/api/v1/legal-entities/" + main + "/logo").header("Authorization", bearer(token)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var image = ImageIO.read(new ByteArrayInputStream(stored));
        assertThat(image.getWidth()).isLessThanOrEqualTo(900);
        assertThat(image.getHeight()).isLessThanOrEqualTo(400);

        // A viewer can see documents and the logo, but cannot change the profile.
        String viewer = viewerToken(tenant);
        mvc.perform(put("/api/v1/legal-entities/" + main + "/logo").header("Authorization", bearer(viewer))
                        .contentType(MediaType.IMAGE_JPEG).content(logoFile()))
                .andExpect(status().isForbidden());
        send(viewer, "PUT", "/api/v1/legal-entities/" + main, profile, 403);

        // Sales documents.
        UUID customer = UUID.fromString(postJson(token, "/api/v1/sales/customers", Map.of(
                "code", "KR", "name", "Kenya Railways", "kraPin", "P051234567X", "currency", "KES",
                "paymentTermsDays", 30, "address", "Workshop Road")).get("id").asString());
        send(token, "PUT", "/api/v1/etims/settings", Map.of("entityId", main, "mode", "SIMULATOR",
                "deviceSerial", "KRACU0100001"), 200);
        JsonNode quote = postJson(token, "/api/v1/sales/quotations", Map.of("entityId", main, "customerId", customer,
                "reference", "Block A cabling",
                "lines", List.of(line("Cat6A structured cabling, block A", "2", "50000", "B"),
                        line("Operator training", "1", "10000", "A"))));
        String quoteId = quote.at("/header/id").asString();
        String q = text(pdf(viewer, "/api/v1/documents/quotations/" + quoteId + ".pdf", false));
        assertThat(q).contains("QUOTATION", "QUO-000001", "Docs Engineering Ltd", "KRA PIN: P051234567X",
                "Kenya Railways", "Cat6A structured cabling", "126,000.00", "KCB, account 1234567890");
        assertThat(imageCount(pdf(token, "/api/v1/documents/quotations/" + quoteId + ".pdf", true))).isEqualTo(1);

        String invoiceId = postJson(token, "/api/v1/sales/quotations/" + quoteId + "/invoice", null).at("/header/id").asString();
        assertThat(text(pdf(token, "/api/v1/documents/invoices/" + invoiceId + ".pdf", false))).contains("INVOICE", "DRAFT");
        send(token, "POST", "/api/v1/sales/invoices/" + invoiceId + "/post", null, 200);
        String inv = text(pdf(token, "/api/v1/documents/invoices/" + invoiceId + ".pdf", false));
        assertThat(inv).contains("TAX INVOICE", "INV-000001", "CU serial number", "not a valid KRA tax invoice")
                .doesNotContain("DRAFT");

        String receiptId = postJson(token, "/api/v1/sales/receipts", Map.of(
                "entityId", main, "customerId", customer, "bankAccountId", accountId(token, main, "1010"),
                "method", "MPESA", "amount", "124000", "withheldVat", "2000",
                "allocations", List.of(Map.of("invoiceId", invoiceId, "amount", "126000")))).at("/receipt/id").asString();
        assertThat(text(pdf(token, "/api/v1/documents/receipts/" + receiptId + ".pdf", false)))
                .contains("RECEIPT", "RCT-000001", "INV-000001", "M-PESA", "126,000.00");
        assertThat(text(pdf(token, "/api/v1/documents/invoices/" + invoiceId + ".pdf", false)))
                .contains("Paid", "Balance due (KES)");

        // Purchasing documents.
        UUID supplier = UUID.fromString(postJson(token, "/api/v1/purchasing/suppliers", Map.of(
                "code", "CABLES", "name", "Cables Ltd", "currency", "KES", "paymentTermsDays", 30)).get("id").asString());
        String poId = postJson(token, "/api/v1/purchasing/orders", Map.of("entityId", main, "supplierId", supplier,
                "lines", List.of(line("Cat6A cable, 305 m boxes", "40", "25000", "B")))).at("/header/id").asString();
        assertThat(text(pdf(token, "/api/v1/documents/purchase-orders/" + poId + ".pdf", false)))
                .contains("PURCHASE ORDER", "PO-000001", "Cables Ltd", "1,160,000.00", "DRAFT", "Authorised by");
        send(token, "POST", "/api/v1/purchasing/orders/" + poId + "/approve", null, 200);
        assertThat(text(pdf(token, "/api/v1/documents/purchase-orders/" + poId + ".pdf", false)))
                .contains("Approved by").doesNotContain("DRAFT");

        String billId = send(token, "POST", "/api/v1/purchasing/orders/" + poId + "/bill",
                Map.of("supplierInvoiceNumber", "CBL-7781"), 201).at("/header/id").asString();
        send(token, "POST", "/api/v1/purchasing/bills/" + billId + "/post", null, 200);
        assertThat(text(pdf(token, "/api/v1/documents/bills/" + billId + ".pdf", false)))
                .contains("SUPPLIER BILL", "BILL-000001", "CBL-7781", "PO-000001");

        String paymentId = postJson(token, "/api/v1/purchasing/payments", Map.of(
                "entityId", main, "supplierId", supplier, "bankAccountId", accountId(token, main, "1010"),
                "amount", "1160000", "allocations", List.of(Map.of("billId", billId, "amount", "1160000"))))
                .at("/payment/id").asString();
        assertThat(text(pdf(token, "/api/v1/documents/payments/" + paymentId + ".pdf", false)))
                .contains("PAYMENT VOUCHER", "PAY-000001", "BILL-000001");

        // Removing the logo falls back to the company name in large type.
        mvc.perform(delete("/api/v1/legal-entities/" + main + "/logo").header("Authorization", bearer(token)))
                .andExpect(status().isOk());
        assertThat(imageCount(pdf(token, "/api/v1/documents/quotations/" + quoteId + ".pdf", false))).isZero();
        mvc.perform(get("/api/v1/legal-entities/" + main + "/logo").header("Authorization", bearer(token)))
                .andExpect(status().isNotFound());
    }

    @Test
    void documentsOfAnotherOrganisationAreNotFound() throws Exception {
        Tenant a = provisionTenant("docsa");
        String tokenA = loginAdmin(a);
        UUID mainA = entityId(tokenA, "MAIN");
        UUID customer = UUID.fromString(postJson(tokenA, "/api/v1/sales/customers", Map.of(
                "code", "C1", "name", "C1 Ltd", "currency", "KES", "paymentTermsDays", 30)).get("id").asString());
        String quoteId = postJson(tokenA, "/api/v1/sales/quotations", Map.of("entityId", mainA, "customerId", customer,
                "lines", List.of(line("Survey", "1", "1000", "B")))).at("/header/id").asString();
        mvc.perform(put("/api/v1/legal-entities/" + mainA + "/logo").header("Authorization", bearer(tokenA))
                        .contentType(MediaType.IMAGE_JPEG).content(logoFile()))
                .andExpect(status().isOk());

        String tokenB = loginAdmin(provisionTenant("docsb"));
        mvc.perform(get("/api/v1/documents/quotations/" + quoteId + ".pdf").header("Authorization", bearer(tokenB)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/legal-entities/" + mainA + "/logo").header("Authorization", bearer(tokenB)))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/v1/legal-entities/" + mainA + "/logo").header("Authorization", bearer(tokenB))
                        .contentType(MediaType.IMAGE_JPEG).content(logoFile()))
                .andExpect(status().isNotFound());
    }
}
