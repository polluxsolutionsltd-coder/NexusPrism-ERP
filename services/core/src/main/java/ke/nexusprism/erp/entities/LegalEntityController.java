package ke.nexusprism.erp.entities;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.Map;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/legal-entities")
public class LegalEntityController {

    private final LegalEntityRepository entities;
    private final AuditService audit;

    public LegalEntityController(LegalEntityRepository entities, AuditService audit) {
        this.entities = entities;
        this.audit = audit;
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
        var created = entities.insert(request.code(), request.name(), request.taxPin(),
                request.baseCurrency(), request.countryCode());
        audit.record(AuthenticatedUser.userId(), "LEGAL_ENTITY_CREATED", "legal_entity", created.id(),
                Map.of("code", created.code(), "name", created.name()));
        return created;
    }

    public record NewLegalEntity(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{2,20}") String code,
            @NotBlank String name,
            String taxPin,
            @NotBlank @Pattern(regexp = "[A-Za-z]{3}") String baseCurrency,
            @NotBlank @Pattern(regexp = "[A-Za-z]{2}") String countryCode) {
    }
}
