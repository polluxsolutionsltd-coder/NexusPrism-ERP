package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** Pollux's hosted service needs no licence, and issues none without its signing key. */
class HostedLicenceTest extends ApiTestSupport {

    @Test
    void hostedServiceNeedsNoLicence() throws Exception {
        Tenant t = provisionTenant("hosted");
        String admin = loginAdmin(t);
        assertThat(getJson(admin, "/api/v1/licence").get("state").asString()).isEqualTo("NOT_REQUIRED");
        assertThat(getJson(admin, "/api/v1/billing/status").get("state").asString()).isEqualTo("COMPLIMENTARY");
        mvc.perform(put("/api/v1/platform/licence").header("X-Platform-Admin-Key", PLATFORM_KEY)
                .contentType(MediaType.APPLICATION_JSON).content("{\"licence\":\"NPLIC1.a.b\"}"))
                .andExpect(status().isConflict());
        String issued = mvc.perform(get("/api/v1/platform/licences").header("X-Platform-Admin-Key", PLATFORM_KEY))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(issued).get("canIssue").asBoolean()).isFalse();
    }
}
