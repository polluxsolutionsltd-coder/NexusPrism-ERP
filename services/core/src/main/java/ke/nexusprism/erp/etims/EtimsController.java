package ke.nexusprism.erp.etims;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/etims")
public class EtimsController {

    private final EtimsService etims;
    private final LegalEntityRepository entities;
    private final AuditService audit;

    public EtimsController(EtimsService etims, LegalEntityRepository entities, AuditService audit) {
        this.etims = etims;
        this.entities = entities;
        this.audit = audit;
    }

    @GetMapping("/settings")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public EtimsSettings.View settings(@RequestParam UUID entityId) {
        entities.require(entityId);
        return etims.settings(entityId).view();
    }

    @PutMapping("/settings")
    @PreAuthorize("hasAuthority('etims.manage')")
    @Transactional
    public EtimsSettings.View saveSettings(@Valid @RequestBody SettingsRequest r) {
        var entity = entities.require(r.entityId());
        var current = etims.settings(r.entityId());
        if (!"OFF".equals(r.mode()) && !"KE".equals(entity.countryCode())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "eTIMS is for companies registered in Kenya; " + entity.name() + " is not");
        }
        if (!"OFF".equals(r.mode()) && (entity.taxPin() == null || entity.taxPin().isBlank())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Add the company's KRA PIN before switching eTIMS on");
        }
        boolean hasKey = (r.cmcKey() != null && !r.cmcKey().isBlank()) || current.cmcKey() != null;
        if ("OSCU".equals(r.mode()) && (r.baseUrl() == null || r.baseUrl().isBlank() || !hasKey)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "OSCU mode needs the eTIMS address and the communication key issued by KRA");
        }
        if (r.baseUrl() != null && !r.baseUrl().isBlank() && !r.baseUrl().startsWith("https://")
                && !r.baseUrl().matches("http://(localhost|127\\.0\\.0\\.1)(:\\d+)?(/.*)?")) {
            // Plain http is only allowed to a control unit on the same machine (VSCU-style setups and tests).
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The eTIMS address must start with https://");
        }
        etims.saveSettings(new EtimsSettings(r.entityId(), r.mode(), r.branchId() == null ? "00" : r.branchId(),
                blankToNull(r.deviceSerial()), blankToNull(r.baseUrl()), r.cmcKey(),
                r.defaultItemClassCode() == null ? "99000000" : r.defaultItemClassCode(),
                r.defaultPackageUnit() == null ? "NT" : r.defaultPackageUnit(),
                r.defaultQuantityUnit() == null ? "U" : r.defaultQuantityUnit()));
        audit.record(AuthenticatedUser.userId(), "ETIMS_SETTINGS_CHANGED", "legal_entity", r.entityId(),
                Map.of("mode", r.mode(), "keyChanged", r.cmcKey() != null && !r.cmcKey().isBlank()));
        return etims.settings(r.entityId()).view();
    }

    @GetMapping("/submissions")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public List<EtimsService.Submission> submissions(@RequestParam UUID entityId,
            @RequestParam(required = false) String status) {
        entities.require(entityId);
        return etims.list(entityId, status);
    }

    @GetMapping("/invoices/{invoiceId}")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public EtimsService.Submission forInvoice(@PathVariable UUID invoiceId) {
        var s = etims.forInvoice(invoiceId);
        if (s == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "This invoice has not been queued for eTIMS");
        }
        return s;
    }

    /** Sends a pending or failed submission again. Not transactional: it calls KRA. */
    @PostMapping("/submissions/{id}/send")
    @PreAuthorize("hasAuthority('sales.post')")
    public EtimsService.Submission send(@PathVariable UUID id) {
        return etims.send(id);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    public record SettingsRequest(@NotNull UUID entityId,
            @NotNull @Pattern(regexp = "OFF|SIMULATOR|OSCU") String mode,
            @Pattern(regexp = "[0-9]{2}") String branchId,
            String deviceSerial,
            String baseUrl,
            String cmcKey,
            @Pattern(regexp = "[0-9A-Za-z]{1,20}") String defaultItemClassCode,
            @Pattern(regexp = "[0-9A-Za-z]{1,5}") String defaultPackageUnit,
            @Pattern(regexp = "[0-9A-Za-z]{1,5}") String defaultQuantityUnit) {
    }
}
