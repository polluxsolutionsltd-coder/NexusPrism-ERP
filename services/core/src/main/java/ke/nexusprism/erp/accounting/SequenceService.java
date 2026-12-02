package ke.nexusprism.erp.accounting;

import java.util.UUID;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Gapless document numbers per company and document type. The row lock taken by the
 * upsert serialises concurrent callers, and a rolled-back transaction gives its number back.
 */
@Service
public class SequenceService {

    private final JdbcClient jdbc;

    public SequenceService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long nextValue(UUID entityId, String docType) {
        return jdbc.sql("""
                INSERT INTO document_sequences (tenant_id, legal_entity_id, doc_type, next_value)
                VALUES (:tenant, :entity, :type, 2)
                ON CONFLICT (tenant_id, legal_entity_id, doc_type)
                DO UPDATE SET next_value = document_sequences.next_value + 1
                RETURNING next_value - 1
                """)
                .param("tenant", TenantContext.require())
                .param("entity", entityId)
                .param("type", docType)
                .query(Long.class)
                .single();
    }

    /** For example {@code next(entity, "INV")} gives {@code INV-000042}. */
    public String next(UUID entityId, String docType) {
        return format(docType, nextValue(entityId, docType));
    }

    public static String format(String docType, long value) {
        return "%s-%06d".formatted(docType, value);
    }
}
