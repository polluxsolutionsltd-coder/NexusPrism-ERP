package ke.nexusprism.erp.licensing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/** The app reads keys made by tools/licence/LicenceTool.java, and refuses altered ones. */
class LicenceCodecTest {

    /** Made with: java LicenceTool.java issue --key <test private key> --customer 'Test "Quoted" Ltd' ... */
    private static final String FROM_TOOL = "NPLIC1.eyJpZCI6IjE2NDdjZGM0LTgxMTAtNGE2YS1hMzFhLWY0NDJmNjljN2M5YSIsImN1c3RvbWVyIjoiVGVzdCBcIlF1b3RlZFwiIEx0ZCIsInBsYW4iOiJFbnRlcnByaXNlIiwibWF4VXNlcnMiOjI1LCJtYXhDb21wYW5pZXMiOm51bGwsIm1heFdvcmtzcGFjZXMiOjEsIndoaXRlTGFiZWwiOnRydWUsImlzc3VlZE9uIjoiMjAyNi0xMi0wNCIsImV4cGlyZXNPbiI6IjIwMjctMTItMzEiLCJncmFjZURheXMiOjE0LCJzdXBwb3J0VW50aWwiOm51bGx9.oO920P1MrkgcrB6XD6XMWdL6TKAnqBUjVk2eMfxhufhQn2w8BZ8PFxhUAHdmhMJ2iXo0Ze5iMhSCVBPw_f0QDA";

    private final JsonMapper json = JsonMapper.builder().build();

    private static String publicKey() throws Exception {
        try (var in = new ClassPathResource("licensing/licence-public-key.txt").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.US_ASCII);
        }
    }

    @Test
    void readsKeysFromTheLicenceTool() throws Exception {
        Licence l = LicenceCodec.verify(FROM_TOOL, LicenceCodec.publicKey(publicKey()), json);
        assertThat(l.customer()).isEqualTo("Test \"Quoted\" Ltd");
        assertThat(l.plan()).isEqualTo("Enterprise");
        assertThat(l.maxUsers()).isEqualTo(25);
        assertThat(l.maxCompanies()).isNull();
        assertThat(l.maxWorkspaces()).isEqualTo(1);
        assertThat(l.whiteLabel()).isTrue();
        assertThat(l.expiresOn()).isEqualTo(LocalDate.of(2027, 12, 31));
        assertThat(l.graceDays()).isEqualTo(14);
    }

    @Test
    void refusesAlteredKeys() throws Exception {
        var key = LicenceCodec.publicKey(publicKey());
        String[] p = FROM_TOOL.split("\\.");
        String payload = new String(java.util.Base64.getUrlDecoder().decode(p[1]), StandardCharsets.UTF_8)
                .replace("\"maxUsers\":25", "\"maxUsers\":99");
        String moreUsers = p[0] + "." + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + p[2];
        assertThat(moreUsers).isNotEqualTo(FROM_TOOL);
        assertThatThrownBy(() -> LicenceCodec.verify(moreUsers, key, json))
                .isInstanceOf(LicenceCodec.InvalidLicenceException.class);
        assertThatThrownBy(() -> LicenceCodec.verify(FROM_TOOL + "x", key, json))
                .isInstanceOf(LicenceCodec.InvalidLicenceException.class);
    }
}
