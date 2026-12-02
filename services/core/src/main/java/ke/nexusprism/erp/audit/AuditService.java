package ke.nexusprism.erp.audit;

import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Appends entries to the tenant's audit log. Callers run inside the business transaction. */
@Service
public class AuditService {

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public AuditService(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void record(UUID actorUserId, String action, String entityType, Object entityId, Map<String, ?> details) {
        jdbc.sql("""
                INSERT INTO audit_log (tenant_id, actor_user_id, action, entity_type, entity_id, details)
                VALUES (:tenant, :actor, :action, :type, :entityId, CAST(:details AS jsonb))
                """)
                .param("tenant", TenantContext.require())
                .param("actor", actorUserId)
                .param("action", action)
                .param("type", entityType)
                .param("entityId", entityId == null ? null : entityId.toString())
                .param("details", json.writeValueAsString(details == null ? Map.of() : details))
                .update();
    }
}
