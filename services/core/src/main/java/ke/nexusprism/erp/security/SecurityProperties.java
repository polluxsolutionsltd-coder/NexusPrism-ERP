package ke.nexusprism.erp.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param jwtSecret        shared HMAC secret, also used by the Node.js realtime service (at least 32 bytes)
 * @param jwtIssuer        issuer claim written into and required on every token
 * @param tokenTtl         how long an access token stays valid
 * @param platformAdminKey key required in the X-Platform-Admin-Key header to provision tenants
 */
@Validated
@ConfigurationProperties("nexusprism.security")
public record SecurityProperties(
        @NotBlank @Size(min = 32) String jwtSecret,
        @NotBlank String jwtIssuer,
        Duration tokenTtl,
        @NotBlank @Size(min = 24) String platformAdminKey) {

    public SecurityProperties {
        if (tokenTtl == null) {
            tokenTtl = Duration.ofHours(8);
        }
    }
}
