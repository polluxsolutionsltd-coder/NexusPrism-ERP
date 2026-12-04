package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
import tools.jackson.databind.JsonNode;

class CountryPacksTest extends ApiTestSupport {

    private static Map<String, Object> line(String description, String price, String tax) {
        return Map.of("description", description, "quantity", "1", "unitPrice", price, "taxCode", tax);
    }

    private String pdfText(String token, String path) throws Exception {
        byte[] body = mvc.perform(get(path).header("Authorization", bearer(token)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var reader = new PdfReader(body);
        try {
            return new PdfTextExtractor(reader).getTextFromPage(1);
        } finally {
            reader.close();
        }
    }

    @Test
    void documentsAreTaxedByTheCompanysCountry() throws Exception {
        Tenant tenant = provisionTenant("packs");
        String token = loginAdmin(tenant);

        JsonNode packs = getJson(token, "/api/v1/country-packs");
        assertThat(packs.findValuesAsString("code")).contains("KE", "UG", "TZ", "RW", "ET", "DJ", "XS");

        UUID uganda = UUID.fromString(postJson(token, "/api/v1/legal-entities", Map.of("code", "PUG",
                "name", "Pollux Uganda", "taxPin", "1000123456", "baseCurrency", "UGX", "countryCode", "UG"))
                .get("id").asString());
        JsonNode entity = getJson(token, "/api/v1/legal-entities/" + uganda);
        assertThat(entity.at("/countryPack/taxIdLabel").asString()).isEqualTo("TIN");
        assertThat(entity.at("/countryPack/taxCodes/1/rate").decimalValue()).isEqualByComparingTo("0.18");

        String customer = postJson(token, "/api/v1/sales/customers", Map.of("code", "KAMPALA",
                "name", "Kampala Cement", "currency", "UGX", "paymentTermsDays", 30)).get("id").asString();

        // Uganda's standard rate is 18%, and it has no reduced rate.
        JsonNode invoice = postJson(token, "/api/v1/sales/invoices", Map.of("entityId", uganda, "customerId", customer,
                "lines", List.of(line("Weighbridge service", "1000000", "B"), line("Training", "200000", "A"))));
        assertThat(invoice.at("/header/taxTotal").decimalValue()).isEqualByComparingTo("180000");
        JsonNode refused = send(token, "POST", "/api/v1/sales/invoices", Map.of("entityId", uganda,
                "customerId", customer, "lines", List.of(line("Fuel", "1000", "E"))), 422);
        assertThat(refused.toString()).contains("Uganda", "reduced");

        // The same tax code is 16% for the Kenyan company.
        UUID kenya = entityId(token, "MAIN");
        String keCustomer = postJson(token, "/api/v1/sales/customers", Map.of("code", "BAMBURI",
                "name", "Bamburi", "currency", "KES", "paymentTermsDays", 30)).get("id").asString();
        assertThat(postJson(token, "/api/v1/sales/invoices", Map.of("entityId", kenya, "customerId", keCustomer,
                "lines", List.of(line("Weighbridge service", "1000000", "B")))).at("/header/taxTotal").decimalValue())
                .isEqualByComparingTo("160000");

        // The printed invoice uses Uganda's words for the tax number.
        String text = pdfText(token, "/api/v1/documents/invoices/" + invoice.at("/header/id").asString() + ".pdf");
        assertThat(text).contains("TIN: 1000123456", "18%").doesNotContain("KRA");

        // Djibouti calls it TVA at 10%.
        UUID djibouti = UUID.fromString(postJson(token, "/api/v1/legal-entities", Map.of("code", "PDJ",
                "name", "Pollux Djibouti", "baseCurrency", "DJF", "countryCode", "DJ")).get("id").asString());
        String djCustomer = postJson(token, "/api/v1/sales/customers", Map.of("code", "PORT",
                "name", "Port de Djibouti", "currency", "DJF", "paymentTermsDays", 30)).get("id").asString();
        assertThat(postJson(token, "/api/v1/sales/invoices", Map.of("entityId", djibouti, "customerId", djCustomer,
                "lines", List.of(line("Rail weighing", "500000", "B")))).at("/header/taxTotal").decimalValue())
                .isEqualByComparingTo("50000");

        // A country without a pack has no standard rate to apply.
        UUID other = UUID.fromString(postJson(token, "/api/v1/legal-entities", Map.of("code", "PZA",
                "name", "Pollux SA", "baseCurrency", "ZAR", "countryCode", "ZA")).get("id").asString());
        String zaCustomer = postJson(token, "/api/v1/sales/customers", Map.of("code", "JOBURG",
                "name", "Joburg Mines", "currency", "ZAR", "paymentTermsDays", 30)).get("id").asString();
        send(token, "POST", "/api/v1/sales/invoices", Map.of("entityId", other, "customerId", zaCustomer,
                "lines", List.of(line("Survey", "1000", "B"))), 422);
        postJson(token, "/api/v1/sales/invoices", Map.of("entityId", other, "customerId", zaCustomer,
                "lines", List.of(line("Export survey", "1000", "C"))));

        // eTIMS is Kenyan; payroll has no Djibouti pack yet.
        send(token, "PUT", "/api/v1/etims/settings", Map.of("entityId", uganda, "mode", "SIMULATOR"), 422);
        JsonNode payroll = send(token, "POST", "/api/v1/payroll/runs", Map.of("entityId", djibouti,
                "period", "2026-11-01", "payDate", "2026-11-27"), 422);
        assertThat(payroll.toString()).contains("Djibouti");
    }
}
