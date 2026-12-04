package ke.nexusprism.erp.integrations;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.security.IntegrationKeyFilter;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Integration keys: how a product platform (JETTEX, KOIP, ECTS and others) signs in to send
 * device events for one company. The whole key is shown once, when it is made; only its hash
 * is kept, so a lost key is revoked and replaced, never shown again.
 */
@RestController
@RequestMapping("/api/v1/integrations/keys")
public class IntegrationKeyController {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String LOWER = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final String MIXED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AuditService audit;

    public IntegrationKeyController(JdbcClient jdbc, LegalEntityRepository entities, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.audit = audit;
    }

    public record Key(UUID id, UUID legalEntityId, String name, String prefix, String createdByName,
            OffsetDateTime createdAt, OffsetDateTime lastUsedAt, OffsetDateTime revokedAt, String revokedByName,
            long eventsLast7Days) {
    }

    /** A new key, with the secret: the only time it is shown. */
    public record NewKey(Key key, String secret) {
    }

    public record KeyRequest(@NotNull UUID entityId, @NotBlank String name) {
    }

    private static final String SELECT_SQL = """
            SELECT k.id, k.legal_entity_id, k.name, k.prefix, cu.full_name AS created_by_name, k.created_at,
                   k.last_used_at, k.revoked_at, ru.full_name AS revoked_by_name,
                   (SELECT count(*) FROM device_events e
                     WHERE e.key_id = k.id AND e.received_at > now() - interval '7 days') AS events_last7_days
            FROM integration_keys k
            LEFT JOIN users cu ON cu.id = k.created_by
            LEFT JOIN users ru ON ru.id = k.revoked_by
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('integrations.manage')")
    @Transactional(readOnly = true)
    public List<Key> list(@RequestParam UUID entityId) {
        entities.require(entityId);
        return jdbc.sql(SELECT_SQL + " WHERE k.legal_entity_id = :e ORDER BY k.revoked_at NULLS FIRST, k.created_at DESC")
                .param("e", entityId).query(Key.class).list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('integrations.manage')")
    @Transactional
    public NewKey create(@Valid @RequestBody KeyRequest r) {
        entities.require(r.entityId());
        String name = r.name().trim();
        if (name.length() > 80) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Keep the name to 80 characters");
        }
        String prefix = random(LOWER, 10);
        String secret = "npk_" + prefix + "_" + random(MIXED, 32);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO integration_keys (id, tenant_id, legal_entity_id, name, prefix, key_hash, created_by)
                VALUES (:id, :tenant, :entity, :name, :prefix, :hash, :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", r.entityId())
                .param("name", name)
                .param("prefix", prefix)
                .param("hash", IntegrationKeyFilter.sha256(secret))
                .param("user", AuthenticatedUser.userId())
                .update();
        audit.record(AuthenticatedUser.userId(), "INTEGRATION_KEY_CREATED", "integration_key", id,
                Map.of("name", name, "prefix", prefix));
        return new NewKey(find(id), secret);
    }

    /** Stops a key working at once. A revoked key cannot be turned back on. */
    @PostMapping("/{id}/revoke")
    @PreAuthorize("hasAuthority('integrations.manage')")
    @Transactional
    public Key revoke(@PathVariable UUID id) {
        Key k = find(id);
        if (k.revokedAt() != null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "That key has already been revoked");
        }
        jdbc.sql("UPDATE integration_keys SET revoked_at = now(), revoked_by = :user WHERE id = :id")
                .param("user", AuthenticatedUser.userId()).param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "INTEGRATION_KEY_REVOKED", "integration_key", id,
                Map.of("name", k.name(), "prefix", k.prefix()));
        return find(id);
    }

    private Key find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE k.id = :id").param("id", id).query(Key.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Integration key not found"));
    }

    private static String random(String alphabet, int length) {
        var sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        }
        return sb.toString();
    }
}
