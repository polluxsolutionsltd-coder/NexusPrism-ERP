package ke.nexusprism.erp.signup;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param enabled         whether firms may create their own workspace from the sign-in page
 * @param trialDays       how long a new workspace's trial lasts
 * @param maxPerHourPerIp sign-ups allowed from one address in an hour
 */
@ConfigurationProperties("nexusprism.signup")
public record SignupProperties(boolean enabled, Integer trialDays, Integer maxPerHourPerIp) {

    public SignupProperties {
        if (trialDays == null) {
            trialDays = 30;
        }
        if (maxPerHourPerIp == null) {
            maxPerHourPerIp = 5;
        }
    }
}
