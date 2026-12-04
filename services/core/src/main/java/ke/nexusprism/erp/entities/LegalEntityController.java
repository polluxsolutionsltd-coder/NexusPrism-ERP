package ke.nexusprism.erp.entities;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.billing.SubscriptionService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/legal-entities")
public class LegalEntityController {

    private final LegalEntityRepository entities;
    private final AuditService audit;
    private final SubscriptionService subscriptions;

    public LegalEntityController(LegalEntityRepository entities, AuditService audit, SubscriptionService subscriptions) {
        this.entities = entities;
        this.audit = audit;
        this.subscriptions = subscriptions;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('entities.read')")
    @Transactional(readOnly = true)
    public List<LegalEntityRepository.LegalEntity> list() {
        return entities.findAll();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('entities.manage')")
    @Transactional
    public LegalEntityRepository.LegalEntity create(@Valid @RequestBody NewLegalEntity request) {
        subscriptions.requireRoomForCompany();
        var created = entities.insert(request.code(), request.name(), request.taxPin(),
                request.baseCurrency(), request.countryCode());
        audit.record(AuthenticatedUser.userId(), "LEGAL_ENTITY_CREATED", "legal_entity", created.id(),
                Map.of("code", created.code(), "name", created.name()));
        return created;
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('entities.read')")
    @Transactional(readOnly = true)
    public LegalEntityRepository.LegalEntity get(@PathVariable UUID id) {
        return entities.require(id);
    }

    /** Updates the company profile: the details printed on its documents. */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('entities.manage')")
    @Transactional
    public LegalEntityRepository.LegalEntity updateProfile(@PathVariable UUID id, @Valid @RequestBody ProfileRequest request) {
        var current = entities.require(id);
        entities.updateProfile(id, request.name().trim(), upper(blankToNull(request.taxPin())), blankToNull(request.address()),
                blankToNull(request.phone()), blankToNull(request.email()), blankToNull(request.website()),
                blankToNull(request.paymentDetails()));
        Map<String, Object> details = new HashMap<>();
        details.put("code", current.code());
        details.put("name", request.name().trim());
        audit.record(AuthenticatedUser.userId(), "LEGAL_ENTITY_PROFILE_UPDATED", "legal_entity", id, details);
        return entities.require(id);
    }

    /** The company logo. Any signed-in user of the organisation may see it. */
    @GetMapping("/{id}/logo")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> logo(@PathVariable UUID id) {
        var logo = entities.findLogo(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "This company has no logo"));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(logo.contentType()))
                .cacheControl(CacheControl.noCache().cachePrivate())
                .body(logo.image());
    }

    /** Replaces the company logo. The body is the PNG or JPEG file itself. */
    @PutMapping(value = "/{id}/logo", consumes = {MediaType.IMAGE_PNG_VALUE, MediaType.IMAGE_JPEG_VALUE,
            MediaType.IMAGE_GIF_VALUE, MediaType.APPLICATION_OCTET_STREAM_VALUE})
    @PreAuthorize("hasAuthority('entities.manage')")
    @Transactional
    public LegalEntityRepository.LegalEntity uploadLogo(@PathVariable UUID id, InputStream body) throws IOException {
        var entity = entities.require(id);
        var logo = LogoImages.normalise(LogoImages.readUpload(body));
        entities.saveLogo(id, logo);
        audit.record(AuthenticatedUser.userId(), "LEGAL_ENTITY_LOGO_CHANGED", "legal_entity", id,
                Map.of("code", entity.code(), "width", logo.width(), "height", logo.height()));
        return entities.require(id);
    }

    @DeleteMapping("/{id}/logo")
    @PreAuthorize("hasAuthority('entities.manage')")
    @Transactional
    public LegalEntityRepository.LegalEntity deleteLogo(@PathVariable UUID id) {
        var entity = entities.require(id);
        if (entities.deleteLogo(id)) {
            audit.record(AuthenticatedUser.userId(), "LEGAL_ENTITY_LOGO_REMOVED", "legal_entity", id,
                    Map.of("code", entity.code()));
        }
        return entities.require(id);
    }

    private static String upper(String s) {
        return s == null ? null : s.toUpperCase();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    public record ProfileRequest(
            @NotBlank @Size(max = 200) String name,
            @Pattern(regexp = "^$|[A-Za-z][0-9]{9}[A-Za-z]", message = "must be a KRA PIN such as P051234567X") String taxPin,
            @Size(max = 500) String address,
            @Size(max = 100) String phone,
            @Email @Size(max = 200) String email,
            @Size(max = 200) String website,
            @Size(max = 1000) String paymentDetails) {
    }

    public record NewLegalEntity(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{2,20}") String code,
            @NotBlank String name,
            String taxPin,
            @NotBlank @Pattern(regexp = "[A-Za-z]{3}") String baseCurrency,
            @NotBlank @Pattern(regexp = "[A-Za-z]{2}") String countryCode) {
    }
}
