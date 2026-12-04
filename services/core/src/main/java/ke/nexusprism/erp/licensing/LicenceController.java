package ke.nexusprism.erp.licensing;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Licences. In the app, everyone can see the installation's licence. In the operator console
 * (platform admin key), an on-premise installation's IT team installs a new licence key, and Pollux,
 * on its own hosted service, issues licence keys to customers.
 */
@RestController
public class LicenceController {

    private final LicenceService licences;

    public LicenceController(LicenceService licences) {
        this.licences = licences;
    }

    @GetMapping("/api/v1/licence")
    @PreAuthorize("isAuthenticated()")
    public LicenceService.Status licence() {
        return licences.status();
    }

    // ------------------------------------------------------------------------------------
    // Operator: this installation's licence
    // ------------------------------------------------------------------------------------

    @GetMapping("/api/v1/platform/licence")
    public LicenceService.Status installed() {
        return licences.status();
    }

    public record InstallLicence(@NotBlank String licence) {
    }

    /** Installs a licence key from Pollux. Takes effect straight away; no restart needed. */
    @PutMapping("/api/v1/platform/licence")
    public LicenceService.Status install(@Valid @RequestBody InstallLicence request) {
        if (!licences.onPremise()) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "This is the hosted service, which is billed per workspace and needs no licence.");
        }
        return licences.install(request.licence());
    }

    /** Shows what a licence key grants, without installing it. */
    @PostMapping("/api/v1/platform/licence/check")
    public Licence check(@Valid @RequestBody InstallLicence request) {
        return licences.read(request.licence());
    }

    // ------------------------------------------------------------------------------------
    // Operator: issuing licences (Pollux's own service)
    // ------------------------------------------------------------------------------------

    public record Issued(boolean canIssue, List<LicenceService.IssuedLicence> licences) {
    }

    @GetMapping("/api/v1/platform/licences")
    public Issued issued() {
        return new Issued(licences.canIssue(), licences.canIssue() ? licences.issued() : List.of());
    }

    public record IssueLicence(@NotBlank @Size(max = 120) String customer, @NotBlank @Size(max = 60) String plan,
            @Min(1) Integer maxUsers, @Min(1) Integer maxCompanies, @NotNull @Min(1) @Max(1000) Integer maxWorkspaces,
            boolean whiteLabel, @NotNull @Future LocalDate expiresOn, @NotNull @Min(0) @Max(90) Integer graceDays,
            LocalDate supportUntil, @Size(max = 500) String notes) {
    }

    @PostMapping("/api/v1/platform/licences")
    @ResponseStatus(HttpStatus.CREATED)
    public LicenceService.IssuedLicence issue(@Valid @RequestBody IssueLicence r) {
        if (!licences.canIssue()) {
            throw new ApiException(HttpStatus.CONFLICT, "Issuing licences needs NEXUSPRISM_LICENCE_SIGNING_KEY, "
                    + "which is set only on Pollux's own service.");
        }
        return licences.issue(new Licence(null, r.customer(), r.plan(), r.maxUsers(), r.maxCompanies(),
                r.maxWorkspaces(), r.whiteLabel(), null, r.expiresOn(), r.graceDays(), r.supportUntil()), r.notes());
    }
}
