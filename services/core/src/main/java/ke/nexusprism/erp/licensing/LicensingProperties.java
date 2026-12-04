package ke.nexusprism.erp.licensing;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How this copy of NexusPrism runs.
 *
 * @param mode        SAAS (Pollux's hosted service, billed per workspace) or ON_PREMISE (a customer's own
 *                    servers, governed by a signed licence)
 * @param licence     a licence key given in the environment, used until one is installed in the app
 * @param licenceFile a file holding the licence key, used the same way
 * @param signingKey  Pollux's private key, only on Pollux's own service, for issuing licences
 */
@ConfigurationProperties("nexusprism.deployment")
public record LicensingProperties(String mode, String licence, String licenceFile, String signingKey) {

    public LicensingProperties {
        mode = mode == null || mode.isBlank() ? "SAAS" : mode.strip().toUpperCase().replace('-', '_');
    }

    public boolean onPremise() {
        return mode.equals("ON_PREMISE");
    }
}
