package ke.nexusprism.erp.entities;

import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class LegalEntityRepository {

    private final JdbcClient jdbc;

    public LegalEntityRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public LegalEntity insert(String code, String name, String taxPin, String baseCurrency, String countryCode) {
        return jdbc.sql("""
                INSERT INTO legal_entities (tenant_id, code, name, tax_pin, base_currency, country_code)
                VALUES (:tenant, :code, :name, :pin, :currency, :country)
                RETURNING id, code, name, tax_pin, base_currency, country_code, is_active
                """)
                .param("tenant", TenantContext.require())
                .param("code", code.toUpperCase())
                .param("name", name)
                .param("pin", taxPin)
                .param("currency", baseCurrency.toUpperCase())
                .param("country", countryCode.toUpperCase())
                .query(LegalEntity.class)
                .single();
    }

    public List<LegalEntity> findAll() {
        return jdbc.sql("""
                SELECT id, code, name, tax_pin, base_currency, country_code, is_active
                FROM legal_entities ORDER BY code
                """)
                .query(LegalEntity.class)
                .list();
    }

    public record LegalEntity(UUID id, String code, String name, String taxPin, String baseCurrency,
            String countryCode, boolean isActive) {
    }
}
