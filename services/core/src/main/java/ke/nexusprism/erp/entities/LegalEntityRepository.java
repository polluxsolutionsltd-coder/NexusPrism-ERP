package ke.nexusprism.erp.entities;

import java.time.LocalDate;
import java.time.OffsetDateTime;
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

    private static final String SELECT_SQL = """
            SELECT e.id, e.code, e.name, e.tax_pin, e.base_currency, e.country_code, e.is_active,
                   e.books_locked_until, e.address, e.phone, e.email, e.website, e.payment_details,
                   l.updated_at AS logo_updated_at
            FROM legal_entities e LEFT JOIN legal_entity_logos l ON l.legal_entity_id = e.id
            """;

    private final JdbcClient jdbc;

    public LegalEntityRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public LegalEntity insert(String code, String name, String taxPin, String baseCurrency, String countryCode) {
        UUID created = jdbc.sql("""
                INSERT INTO legal_entities (tenant_id, code, name, tax_pin, base_currency, country_code)
                VALUES (:tenant, :code, :name, :pin, :currency, :country)
                RETURNING id
                """)
                .param("tenant", TenantContext.require())
                .param("code", code.toUpperCase())
                .param("name", name)
                .param("pin", taxPin)
                .param("currency", baseCurrency.toUpperCase())
                .param("country", countryCode.toUpperCase())
                .query(UUID.class)
                .single();
        // Every company starts with the default chart of accounts.
        jdbc.sql("SELECT seed_default_chart(:tenant, :entity)")
                .param("tenant", TenantContext.require())
                .param("entity", created)
                .query((rs, n) -> 1)
                .single();
        return require(created);
    }

    public Optional<LegalEntity> findById(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE e.id = :id")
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
        return jdbc.sql(SELECT_SQL + " ORDER BY e.code")
                .query(LegalEntity.class)
                .list();
    }

    /** Updates the details printed on the company's documents. */
    public void updateProfile(UUID id, String name, String taxPin, String address, String phone, String email,
            String website, String paymentDetails) {
        jdbc.sql("""
                UPDATE legal_entities SET name = :name, tax_pin = :pin, address = :address, phone = :phone,
                    email = :email, website = :website, payment_details = :payment
                WHERE id = :id
                """)
                .param("id", id)
                .param("name", name)
                .param("pin", taxPin)
                .param("address", address)
                .param("phone", phone)
                .param("email", email)
                .param("website", website)
                .param("payment", paymentDetails)
                .update();
    }

    public Optional<Logo> findLogo(UUID entityId) {
        return jdbc.sql("""
                SELECT content_type, image, width, height, updated_at
                FROM legal_entity_logos WHERE legal_entity_id = :id
                """)
                .param("id", entityId)
                .query(Logo.class)
                .optional();
    }

    public void saveLogo(UUID entityId, Logo logo) {
        jdbc.sql("""
                INSERT INTO legal_entity_logos (legal_entity_id, tenant_id, content_type, image, width, height)
                VALUES (:id, :tenant, :type, :image, :width, :height)
                ON CONFLICT (legal_entity_id) DO UPDATE SET content_type = EXCLUDED.content_type,
                    image = EXCLUDED.image, width = EXCLUDED.width, height = EXCLUDED.height, updated_at = now()
                """)
                .param("id", entityId)
                .param("tenant", TenantContext.require())
                .param("type", logo.contentType())
                .param("image", logo.image())
                .param("width", logo.width())
                .param("height", logo.height())
                .update();
    }

    public boolean deleteLogo(UUID entityId) {
        return jdbc.sql("DELETE FROM legal_entity_logos WHERE legal_entity_id = :id")
                .param("id", entityId)
                .update() > 0;
    }

    public record LegalEntity(UUID id, String code, String name, String taxPin, String baseCurrency,
            String countryCode, boolean isActive, LocalDate booksLockedUntil, String address, String phone,
            String email, String website, String paymentDetails, OffsetDateTime logoUpdatedAt) {

        public boolean hasLogo() {
            return logoUpdatedAt != null;
        }

        /** The company's country pack: its sales tax rates and what its tax number is called. */
        @com.fasterxml.jackson.annotation.JsonProperty("countryPack")
        public ke.nexusprism.erp.countries.CountryPack countryPack() {
            return ke.nexusprism.erp.countries.CountryPacks.of(countryCode);
        }
    }

    public record Logo(String contentType, byte[] image, int width, int height, OffsetDateTime updatedAt) {
    }
}
