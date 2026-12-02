package ke.nexusprism.erp.accounting;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {

    private static final String COLUMNS = "id, legal_entity_id, code, name, type, system_key, is_bank, is_active";

    private final JdbcClient jdbc;

    public AccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Account> findByEntity(UUID entityId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM accounts WHERE legal_entity_id = :entity ORDER BY code")
                .param("entity", entityId)
                .query(Account.class)
                .list();
    }

    public Optional<Account> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM accounts WHERE id = :id")
                .param("id", id)
                .query(Account.class)
                .optional();
    }

    /** The account the automatic postings use for a role such as AR or VAT_OUTPUT. */
    public Account requireSystem(UUID entityId, String systemKey) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM accounts WHERE legal_entity_id = :entity AND system_key = :key")
                .param("entity", entityId)
                .param("key", systemKey)
                .query(Account.class)
                .optional()
                .filter(Account::isActive)
                .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "This company has no active account marked " + systemKey + " in its chart of accounts"));
    }

    /** An active account of the given company, or 422. */
    public Account requireActiveInEntity(UUID accountId, UUID entityId) {
        return findById(accountId)
                .filter(a -> a.legalEntityId().equals(entityId))
                .filter(Account::isActive)
                .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "Account " + accountId + " is not an active account of this company"));
    }

    public Account insert(UUID entityId, String code, String name, String type, boolean isBank) {
        return jdbc.sql("""
                INSERT INTO accounts (tenant_id, legal_entity_id, code, name, type, is_bank)
                VALUES (:tenant, :entity, :code, :name, :type, :bank)
                RETURNING %s
                """.formatted(COLUMNS))
                .param("tenant", TenantContext.require())
                .param("entity", entityId)
                .param("code", code.toUpperCase())
                .param("name", name)
                .param("type", type)
                .param("bank", isBank)
                .query(Account.class)
                .single();
    }

    public Account update(UUID id, String name, boolean isActive) {
        return jdbc.sql("UPDATE accounts SET name = :name, is_active = :active WHERE id = :id RETURNING " + COLUMNS)
                .param("id", id)
                .param("name", name)
                .param("active", isActive)
                .query(Account.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Account not found"));
    }

    public record Account(UUID id, UUID legalEntityId, String code, String name, String type, String systemKey,
            boolean isBank, boolean isActive) {

        /** Income, liability and equity accounts normally carry credit balances. */
        public boolean isCreditNormal() {
            return "INCOME".equals(type) || "LIABILITY".equals(type) || "EQUITY".equals(type);
        }
    }
}
