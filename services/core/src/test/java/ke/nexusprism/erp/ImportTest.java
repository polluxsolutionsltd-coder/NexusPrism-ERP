package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

class ImportTest extends ApiTestSupport {

    private JsonNode upload(String token, String path, String csv, int expected) throws Exception {
        String body = mvc.perform(post(path).header("Authorization", bearer(token))
                        .contentType(MediaType.valueOf("text/csv")).content(csv))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return body.isBlank() ? null : json.readTree(body);
    }

    private static String problems(JsonNode result) {
        StringBuilder s = new StringBuilder();
        for (JsonNode p : result.get("problems")) {
            s.append(p.get("row").asInt()).append(": ").append(p.get("message").asString()).append('\n');
        }
        return s.toString();
    }

    @Test
    void customersAreCheckedRowByRowAndSavedAllOrNothing() throws Exception {
        Tenant t = provisionTenant("imp");
        String admin = loginAdmin(t);
        String bad = """
                Code,Name,Tax number,Email,Phone,Address,Currency,Payment terms days
                ACME,Acme Weighing Ltd,P051234567X,accounts@acme.test,0722000000,"Mombasa Road, Nairobi",KES,30
                KUG,Kampala Scales,1000123456,not-an-email,,,UGX,45
                ACME,Acme again,,,,,,
                TZA,Arusha Mills,,,,,TZS,thirty
                """;
        JsonNode check = upload(admin, "/api/v1/imports/customers", bad, 200);
        assertThat(check.get("rows").asInt()).isEqualTo(4);
        assertThat(check.get("applied").asBoolean()).isFalse();
        assertThat(problems(check)).contains("3: email").contains("4: Customer ACME is in the file twice")
                .contains("5: payment_terms_days");

        // Applying a file with problems saves nothing, not even the good rows.
        JsonNode refused = upload(admin, "/api/v1/imports/customers?apply=true", bad, 200);
        assertThat(refused.get("applied").asBoolean()).isFalse();
        assertThat(getJson(admin, "/api/v1/sales/customers").size()).isZero();

        String good = """
                Code,Name,Tax number,Email,Currency,Payment terms days
                ACME,Acme Weighing Ltd,P051234567X,accounts@acme.test,KES,30
                KUG,Kampala Scales,1000123456,ap@kampala.test,UGX,45
                TZA,Arusha Mills,,,TZS,
                """;
        JsonNode done = upload(admin, "/api/v1/imports/customers?apply=true", good, 200);
        assertThat(problems(done)).isEmpty();
        assertThat(done.get("applied").asBoolean()).isTrue();
        assertThat(done.get("created").asInt()).isEqualTo(3);
        JsonNode list = getJson(admin, "/api/v1/sales/customers");
        assertThat(list.size()).isEqualTo(3);
        // A Ugandan TIN is accepted, not only a KRA PIN.
        boolean ugandan = false;
        for (JsonNode c : list) {
            ugandan |= "1000123456".equals(c.at("/customer/kraPin").asString());
        }
        assertThat(ugandan).isTrue();

        // Records that already exist are reported, not overwritten.
        JsonNode again = upload(admin, "/api/v1/imports/customers", good, 200);
        assertThat(problems(again)).contains("2: Already exists");

        // Suppliers from a semicolon file with a byte-order mark and a quoted name, as Excel saves them.
        JsonNode suppliers = upload(admin, "/api/v1/imports/suppliers?apply=true",
                "﻿code;name;tax_number;bank_details\r\nMETTLER;\"Mettler; Toledo EA\";P000111222Q;KCB 1234\r\n", 200);
        assertThat(problems(suppliers)).isEmpty();
        assertThat(getJson(admin, "/api/v1/purchasing/suppliers").get(0).at("/supplier/name").asString())
                .isEqualTo("Mettler; Toledo EA");

        // A file without the required columns is refused before any row is read.
        JsonNode noName = upload(admin, "/api/v1/imports/customers", "code,email\nX1,a@b.test\n", 200);
        assertThat(problems(noName)).contains("1: The file has no name column");
    }

    @Test
    void openingStockAndTrialBalanceSetTheOpeningBooks() throws Exception {
        Tenant t = provisionTenant("open");
        String admin = loginAdmin(t);
        UUID entity = entityId(admin, "MAIN");
        postJson(admin, "/api/v1/inventory/warehouses", Map.of("entityId", entity, "code", "MAIN", "name", "Main store"));

        JsonNode items = upload(admin, "/api/v1/imports/items?apply=true", """
                code,name,kind,unit,tax_code,sale_price,reorder_level
                LC-100,"Load cell, 100 kg",STOCK,pcs,B,"12,500.00",5
                CAL,Calibration visit,SERVICE,visit,B,8000,
                """, 200);
        assertThat(problems(items)).isEmpty();
        assertThat(items.get("created").asInt()).isEqualTo(2);

        JsonNode accounts = upload(admin, "/api/v1/imports/accounts?apply=true&entityId=" + entity, """
                code,name,type,is_bank
                1035,Bank - Equity current account,ASSET,yes
                """, 200);
        assertThat(problems(accounts)).isEmpty();

        // Opening stock needs a stock item and a date.
        upload(admin, "/api/v1/imports/opening-stock?entityId=" + entity, "item_code,quantity,unit_cost\nLC-100,10,1500\n", 400);
        JsonNode service = upload(admin, "/api/v1/imports/opening-stock?entityId=" + entity + "&date=2026-01-01",
                "item_code,quantity,unit_cost\nCAL,1,100\nNOPE,1,1\n", 200);
        assertThat(problems(service)).contains("2: Item CAL is a service").contains("3: No item NOPE");
        JsonNode stock = upload(admin, "/api/v1/imports/opening-stock?apply=true&entityId=" + entity + "&date=2026-01-01",
                "item_code,warehouse_code,quantity,unit_cost\nLC-100,MAIN,10,\"1,500\"\n", 200);
        assertThat(problems(stock)).isEmpty();
        assertThat(stock.get("notes").get(0).asString()).contains("15000.00");

        // The trial balance must balance; accounts it names must exist.
        String tbPath = "/api/v1/imports/trial-balance?entityId=" + entity + "&date=2026-01-01";
        JsonNode unbalanced = upload(admin, tbPath, "account_code,debit,credit\n1035,100000,\n1300,15000,\n9999,,5\n", 200);
        assertThat(problems(unbalanced)).contains("4: No account 9999");
        unbalanced = upload(admin, tbPath, "account_code,debit,credit\n1035,100000,\n1300,15000,\n", 200);
        assertThat(problems(unbalanced)).contains("Debits (115000").contains("must be equal");

        String equity = accountCode(admin, entity, "RETAINED_EARNINGS");
        String tb = "account_code,account_name,debit,credit\n1035,Equity bank,\"100,000.00\",\n1300,Inventory,\"15,000.00\",\n"
                + equity + ",Retained earnings,,\"115,000.00\"\n";
        JsonNode posted = upload(admin, tbPath + "&apply=true", tb, 200);
        assertThat(problems(posted)).isEmpty();
        assertThat(posted.get("applied").asBoolean()).isTrue();

        // The books at the opening date show exactly the trial balance: inventory was not doubled.
        Map<String, BigDecimal> net = new HashMap<>();
        for (JsonNode r : getJson(admin, "/api/v1/accounting/reports/trial-balance?entityId=" + entity + "&asOf=2026-01-01").get("rows")) {
            net.put(r.get("code").asString(), r.get("debit").decimalValue().subtract(r.get("credit").decimalValue()));
        }
        assertThat(net.get("1035")).isEqualByComparingTo("100000");
        assertThat(net.get("1300")).isEqualByComparingTo("15000");
        assertThat(net.get(equity)).isEqualByComparingTo("-115000");

        // Importing the same trial balance again has nothing to post.
        JsonNode same = upload(admin, tbPath + "&apply=true", tb, 200);
        assertThat(same.get("notes").get(0).asString()).contains("Nothing to post");

        // Each import needs the permission for what it creates.
        String viewer = viewerToken(t);
        upload(viewer, "/api/v1/imports/customers", "code,name\nX1,X\n", 403);
        upload(admin, "/api/v1/imports/accounts", "code,name,type\n1,x,ASSET\n", 400);
        upload(admin, "/api/v1/imports/employees", "code\n", 404);
    }

    private String accountCode(String token, UUID entity, String systemKey) throws Exception {
        for (JsonNode a : getJson(token, "/api/v1/accounting/accounts?entityId=" + entity)) {
            if (!a.get("systemKey").isNull() && systemKey.equals(a.get("systemKey").asString())) {
                return a.get("code").asString();
            }
        }
        throw new AssertionError("No account " + systemKey);
    }
}
