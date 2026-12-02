package ke.nexusprism.erp.etims;

import java.util.UUID;

/** A company's eTIMS connection. The communication key is never sent to the browser. */
public record EtimsSettings(UUID legalEntityId, String mode, String branchId, String deviceSerial, String baseUrl,
        String cmcKey, String defaultItemClassCode, String defaultPackageUnit, String defaultQuantityUnit) {

    public static EtimsSettings off(UUID entityId) {
        return new EtimsSettings(entityId, "OFF", "00", null, null, null, "99000000", "NT", "U");
    }

    public boolean enabled() {
        return !"OFF".equals(mode);
    }

    public View view() {
        return new View(legalEntityId, mode, branchId, deviceSerial, baseUrl, cmcKey != null && !cmcKey.isBlank(),
                defaultItemClassCode, defaultPackageUnit, defaultQuantityUnit);
    }

    public record View(UUID legalEntityId, String mode, String branchId, String deviceSerial, String baseUrl,
            boolean hasCmcKey, String defaultItemClassCode, String defaultPackageUnit, String defaultQuantityUnit) {
    }
}
