package ke.nexusprism.erp.audit;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/audit-log")
public class AuditController {

    private final JdbcClient jdbc;

    public AuditController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('audit.read')")
    @Transactional(readOnly = true)
    public List<AuditEntry> list(@RequestParam(defaultValue = "100") int limit) {
        // No tenant filter here on purpose: row-level security restricts rows to the caller's tenant.
        return jdbc.sql("""
                SELECT id, occurred_at, actor_user_id, action, entity_type, entity_id, details::text AS details
                FROM audit_log ORDER BY occurred_at DESC, id DESC LIMIT :limit
                """)
                .param("limit", Math.clamp(limit, 1, 500))
                .query(AuditEntry.class)
                .list();
    }

    public record AuditEntry(long id, OffsetDateTime occurredAt, UUID actorUserId, String action,
            String entityType, String entityId, String details) {
    }
}
