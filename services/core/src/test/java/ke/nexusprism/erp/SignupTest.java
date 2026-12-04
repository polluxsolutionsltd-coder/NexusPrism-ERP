package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

@TestPropertySource(properties = {"nexusprism.signup.enabled=true", "nexusprism.signup.max-per-hour-per-ip=2"})
class SignupTest extends ApiTestSupport {

    private JsonNode anonymous(String method, String path, Object body, String ip, int expected) throws Exception {
        var req = (method.equals("GET") ? get(path) : post(path)).header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON).content(body == null ? "" : json.writeValueAsString(body));
        String content = mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return content.isBlank() ? null : json.readTree(content);
    }

    private Map<String, Object> form(String slug, String email) {
        Map<String, Object> f = new HashMap<>(Map.of("companyName", "Kampala Weighing Ltd", "slug", slug,
                "countryCode", "UG", "fullName", "Grace Namutebi", "email", email,
                "password", "Weighbridge-2026!", "acceptTerms", true));
        return f;
    }

    @Test
    void firmSignsUpAndStartsWithATrial() throws Exception {
        String slug = "kampala-" + UUID.randomUUID().toString().substring(0, 6);
        String ip = "10.9." + (int) (Math.random() * 250) + ".1";

        JsonNode status = anonymous("GET", "/api/v1/signup", null, ip, 200);
        assertThat(status.get("enabled").asBoolean()).isTrue();
        assertThat(status.get("trialDays").asInt()).isEqualTo(30);
        assertThat(anonymous("GET", "/api/v1/signup/check?slug=" + slug, null, ip, 200).get("available").asBoolean()).isTrue();
        assertThat(anonymous("GET", "/api/v1/signup/check?slug=admin", null, ip, 200).get("available").asBoolean()).isFalse();

        // The terms must be accepted, the password strong, and the hidden field left empty.
        Map<String, Object> noTerms = form(slug, "grace@kampala.test");
        noTerms.put("acceptTerms", false);
        anonymous("POST", "/api/v1/signup", noTerms, "10.8.0.1", 400);
        Map<String, Object> weak = form(slug, "grace@kampala.test");
        weak.put("password", "aaaaaaaaaaaaaa");
        anonymous("POST", "/api/v1/signup", weak, "10.8.0.2", 422);
        Map<String, Object> robot = form(slug, "grace@kampala.test");
        robot.put("website", "http://spam.example");
        anonymous("POST", "/api/v1/signup", robot, "10.8.0.3", 422);

        JsonNode done = anonymous("POST", "/api/v1/signup", form(slug, "Grace@Kampala.test"), ip, 201);
        assertThat(done.get("slug").asString()).isEqualTo(slug);
        assertThat(anonymous("GET", "/api/v1/signup/check?slug=" + slug, null, ip, 200).get("available").asBoolean()).isFalse();
        anonymous("POST", "/api/v1/signup", form(slug, "other@kampala.test"), "10.8.0.4", 409);

        // The new administrator signs in to a Ugandan company in UGX, on a trial.
        String token = login(slug, "grace@kampala.test", "Weighbridge-2026!");
        JsonNode company = getJson(token, "/api/v1/legal-entities").get(0);
        assertThat(company.get("code").asString()).isEqualTo("KAMPAL");
        assertThat(company.get("baseCurrency").asString()).isEqualTo("UGX");
        assertThat(company.at("/countryPack/taxName").asString()).isEqualTo("VAT");
        JsonNode onboarding = getJson(token, "/api/v1/onboarding");
        assertThat(onboarding.get("signupSource").asString()).isEqualTo("SELF");
        assertThat(onboarding.get("trialEndsAt").isNull()).isFalse();
        assertThat(onboarding.get("steps").size()).isEqualTo(6);
        assertThat(onboarding.get("complete").asBoolean()).isFalse();

        // The platform operator sees it, and can suspend it.
        String list = mvc.perform(get("/api/v1/platform/tenants").header("X-Platform-Admin-Key", PLATFORM_KEY))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode mine = null;
        for (JsonNode t : json.readTree(list)) {
            if (t.get("slug").asString().equals(slug)) {
                mine = t;
            }
        }
        assertThat(mine).isNotNull();
        assertThat(mine.get("signupSource").asString()).isEqualTo("SELF");
        assertThat(mine.get("users").asLong()).isEqualTo(1);
        assertThat(mine.get("companies").asLong()).isEqualTo(1);
        mvc.perform(post("/api/v1/platform/tenants/" + mine.get("id").asString() + "/suspend")
                .header("X-Platform-Admin-Key", PLATFORM_KEY)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("tenant", slug, "email", "grace@kampala.test",
                        "password", "Weighbridge-2026!")))).andExpect(status().is4xxClientError());
        mvc.perform(post("/api/v1/platform/tenants/" + mine.get("id").asString() + "/activate")
                .header("X-Platform-Admin-Key", PLATFORM_KEY)).andExpect(status().isOk());
        login(slug, "grace@kampala.test", "Weighbridge-2026!");
        mvc.perform(get("/api/v1/platform/tenants")).andExpect(status().is4xxClientError());

        // One address can only sign up a few times an hour.
        String busy = "10.7." + (int) (Math.random() * 250) + ".9";
        anonymous("POST", "/api/v1/signup", form("a-" + slug, "a@kampala.test"), busy, 201);
        anonymous("POST", "/api/v1/signup", form("b-" + slug, "b@kampala.test"), busy, 201);
        anonymous("POST", "/api/v1/signup", form("c-" + slug, "c@kampala.test"), busy, 429);
    }
}
