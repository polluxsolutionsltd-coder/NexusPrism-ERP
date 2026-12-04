package ke.nexusprism.erp.licensing;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.LocalDate;

/**
 * What a signed licence grants an on-premise installation.
 *
 * @param id            the licence's own number, for support and renewals
 * @param customer      who it is issued to; shown on every licence screen
 * @param plan          a label for what was sold, such as "Enterprise"
 * @param maxUsers      active users a workspace may have, null for no limit
 * @param maxCompanies  companies a workspace may have, null for no limit
 * @param maxWorkspaces workspaces the installation may hold
 * @param whiteLabel    whether "Powered by NexusPrism ERP" may be hidden
 * @param issuedOn      the day it was issued
 * @param expiresOn     the last day it is valid
 * @param graceDays     days after expiry before the installation turns read-only
 * @param supportUntil  the last day of support and updates, null if not sold
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Licence(String id, String customer, String plan, Integer maxUsers, Integer maxCompanies,
        Integer maxWorkspaces, boolean whiteLabel, LocalDate issuedOn, LocalDate expiresOn, Integer graceDays,
        LocalDate supportUntil) {

    public Licence {
        maxWorkspaces = maxWorkspaces == null ? 1 : maxWorkspaces;
        graceDays = graceDays == null ? 14 : graceDays;
    }
}
