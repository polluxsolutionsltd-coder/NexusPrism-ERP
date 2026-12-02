package ke.nexusprism.erp.entities;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class LegalEntityRepository {

    private final JdbcClient jdbc;

    public LegalEntityRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public LegalEntity insert(String code, String name, String taxPin, String baseCurrency, String countryCode) {
        LegalEntity created = jdbc.sql("""
                INSERT INTO legal_entities (tenant_id, code, name, tax_pin, base_currency, country_code)
                VALUES (:tenant, :code, :name, :pin, :currency, :country)
                RETURNING id, code, name, tax_pin, base_currency, country_code, is_active, books_locked_until
                """)
                .param("tenant", TenantContext.require())
                .param("code", code.toUpperCase())
                .param("name", name)
                .param("pin", taxPin)
                .param("currency", baseCurrency.toUpperCase())
                .param("country", countryCode.toUpperCase())
                .query(LegalEntity.class)
                .single();
        // Every company starts with the default chart of accounts.
        jdbc.sql("SELECT seed_default_chart(:tenant, :entity)")
                .param("tenant", TenantContext.require())
                .param("entity", created.id())
                .query((rs, n) -> 1)
                .single();
        return created;
    }

    public Optional<LegalEntity> findById(UUID id) {
        return jdbc.sql("""
                SELECT id, code, name, tax_pin, base_currency, country_code, is_active, books_locked_until
                FROM legal_entities WHERE id = :id
                """)
                .param("id", id)
                .query(LegalEntity.class)
                .optional();
    }

    /** The company, or 404 when it does not exist in the current tenant. */
    public LegalEntity require(UUID id) {
        return findById(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Company not found"));
    }

    public void setLockDate(UUID id, LocalDate lockedUntil) {
        jdbc.sql("UPDATE legal_entities SET books_locked_until = :d WHERE id = :id")
                .param("d", lockedUntil)
                .param("id", id)
                .update();
    }

    public List<LegalEntity> findAll() {
        return jdbc.sql("""
                SELECT id, code, name, tax_pin, base_currency, country_code, is_active, books_locked_until
                FROM legal_entities ORDER BY code
                """)
                .query(LegalEntity.class)
                .list();
    }

    public record LegalEntity(UUID id, String code, String name, String taxPin, String baseCurrency,
            String countryCode, boolean isActive, LocalDate booksLockedUntil) {
    }
}
