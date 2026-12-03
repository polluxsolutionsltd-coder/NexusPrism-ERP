package ke.nexusprism.erp.accounting;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.web.ApiException;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Chart of accounts, business lines and lock dates. */
@RestController
@RequestMapping("/api/v1/accounting")
public class ChartController {

    private final AccountRepository accounts;
    private final LegalEntityRepository entities;
    private final JdbcClient jdbc;
    private final AuditService audit;

    public ChartController(AccountRepository accounts, LegalEntityRepository entities, JdbcClient jdbc,
            AuditService audit) {
        this.accounts = accounts;
        this.entities = entities;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @GetMapping("/accounts")
    @PreAuthorize("hasAuthority('accounting.read')")
    @Transactional(readOnly = true)
    public List<AccountRepository.Account> accounts(@RequestParam UUID entityId) {
        entities.require(entityId);
        return accounts.findByEntity(entityId);
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('accounting.manage')")
    @Transactional
    public AccountRepository.Account createAccount(@Valid @RequestBody NewAccount request) {
        entities.require(request.entityId());
        var created = accounts.insert(request.entityId(), request.code(), request.name(), request.type(),
                Boolean.TRUE.equals(request.isBank()));
        audit.record(AuthenticatedUser.userId(), "ACCOUNT_CREATED", "account", created.id(),
                Map.of("code", created.code(), "name", created.name(), "entityId", request.entityId()));
        return created;
    }

    @PutMapping("/accounts/{id}")
    @PreAuthorize("hasAuthority('accounting.manage')")
    @Transactional
    public AccountRepository.Account updateAccount(@PathVariable UUID id, @Valid @RequestBody AccountChange request) {
        var updated = accounts.update(id, request.name(), request.isActive());
        audit.record(AuthenticatedUser.userId(), "ACCOUNT_UPDATED", "account", id,
                Map.of("name", request.name(), "isActive", request.isActive()));
        return updated;
    }

    @GetMapping("/business-lines")
    @PreAuthorize("hasAuthority('accounting.read')")
    @Transactional(readOnly = true)
    public List<BusinessLine> businessLines() {
        return jdbc.sql("SELECT id, code, name, is_active FROM business_lines ORDER BY name")
                .query(BusinessLine.class)
                .list();
    }

    @PostMapping("/business-lines")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('accounting.manage')")
    @Transactional
    public BusinessLine createBusinessLine(@Valid @RequestBody NewBusinessLine request) {
        var created = jdbc.sql("""
                INSERT INTO business_lines (tenant_id, code, name) VALUES (:tenant, :code, :name)
                RETURNING id, code, name, is_active
                """)
                .param("tenant", TenantContext.require())
                .param("code", request.code().toUpperCase())
                .param("name", request.name())
                .query(BusinessLine.class)
                .single();
        audit.record(AuthenticatedUser.userId(), "BUSINESS_LINE_CREATED", "business_line", created.id(),
                Map.of("code", created.code()));
        return created;
    }

    /** Renames a business line, or stops it being chosen for new documents. */
    @PutMapping("/business-lines/{id}")
    @PreAuthorize("hasAuthority('accounting.manage')")
    @Transactional
    public BusinessLine updateBusinessLine(@PathVariable UUID id, @Valid @RequestBody BusinessLineChange request) {
        var updated = jdbc.sql("""
                UPDATE business_lines SET name = :name, is_active = :active WHERE id = :id
                RETURNING id, code, name, is_active
                """)
                .param("id", id)
                .param("name", request.name().trim())
                .param("active", request.isActive())
                .query(BusinessLine.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Business line not found"));
        audit.record(AuthenticatedUser.userId(), "BUSINESS_LINE_UPDATED", "business_line", id,
                Map.of("name", updated.name(), "active", updated.isActive()));
        return updated;
    }

    /** Refuses any journal dated on or before {@code lockedUntil} for the company; null unlocks. */
    @PutMapping("/lock-date")
    @PreAuthorize("hasAuthority('accounting.manage')")
    @Transactional
    public LegalEntityRepository.LegalEntity setLockDate(@Valid @RequestBody LockDate request) {
        var entity = entities.require(request.entityId());
        entities.setLockDate(entity.id(), request.lockedUntil());
        Map<String, Object> details = new HashMap<>();
        details.put("from", entity.booksLockedUntil() == null ? null : entity.booksLockedUntil().toString());
        details.put("to", request.lockedUntil() == null ? null : request.lockedUntil().toString());
        audit.record(AuthenticatedUser.userId(), "LOCK_DATE_CHANGED", "legal_entity", entity.id(), details);
        return entities.require(entity.id());
    }

    public record NewAccount(
            @NotNull UUID entityId,
            @NotBlank @Pattern(regexp = "[0-9A-Za-z-]{1,20}") String code,
            @NotBlank String name,
            @NotBlank @Pattern(regexp = "ASSET|LIABILITY|EQUITY|INCOME|EXPENSE") String type,
            Boolean isBank) {
    }

    public record AccountChange(@NotBlank String name, boolean isActive) {
    }

    public record BusinessLine(UUID id, String code, String name, boolean isActive) {
    }

    public record NewBusinessLine(@NotBlank @Pattern(regexp = "[A-Za-z0-9_]{2,20}") String code, @NotBlank String name) {
    }

    public record BusinessLineChange(@NotBlank String name, boolean isActive) {
    }

    public record LockDate(@NotNull UUID entityId, LocalDate lockedUntil) {
    }
}
