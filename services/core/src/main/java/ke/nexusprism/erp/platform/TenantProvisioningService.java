package ke.nexusprism.erp.platform;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.identity.RoleRepository;
import ke.nexusprism.erp.identity.UserRepository;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates a tenant with its first legal entity, the built-in roles and an administrator,
 * all in one transaction running as the new tenant so row-level security accepts the rows.
 */
@Service
public class TenantProvisioningService {

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final LegalEntityRepository entities;
    private final RoleRepository roles;
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final AuditService audit;

    public TenantProvisioningService(JdbcClient jdbc, TransactionTemplate tx, LegalEntityRepository entities,
            RoleRepository roles, UserRepository users, PasswordEncoder passwordEncoder, AuditService audit) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.entities = entities;
        this.roles = roles;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
    }

    public ProvisionedTenant provision(PlatformController.ProvisionTenant request) {
        UUID tenantId = UUID.randomUUID();
        return TenantContext.callAs(tenantId, () -> tx.execute(status -> {
            jdbc.sql("""
                    INSERT INTO tenants (id, slug, name, base_currency, country_code, fiscal_year_start_month)
                    VALUES (:id, :slug, :name, :currency, :country, :fyStart)
                    """)
                    .param("id", tenantId)
                    .param("slug", request.slug())
                    .param("name", request.name())
                    .param("currency", request.baseCurrency().toUpperCase())
                    .param("country", request.countryCode().toUpperCase())
                    .param("fyStart", request.fiscalYearStartMonth())
                    .update();

            jdbc.sql("SELECT seed_default_business_lines(:tenant)").param("tenant", tenantId)
                    .query((rs, n) -> 1).single();
            jdbc.sql("SELECT seed_leave_types(:tenant)").param("tenant", tenantId)
                    .query((rs, n) -> 1).single();
            jdbc.sql("SELECT seed_payroll_rates(:tenant)").param("tenant", tenantId)
                    .query((rs, n) -> 1).single();
            jdbc.sql("SELECT seed_country_payroll_rates(:tenant)").param("tenant", tenantId)
                    .query((rs, n) -> 1).single();
            var entity = entities.insert(request.legalEntity().code(), request.legalEntity().name(),
                    request.legalEntity().taxPin(), request.baseCurrency(), request.countryCode());
            UUID adminRoleId = roles.seedSystemRoles();
            UUID adminId = users.insert(request.admin().email(), request.admin().fullName(),
                    passwordEncoder.encode(request.admin().password()));
            users.assignRoles(adminId, List.of(adminRoleId));

            audit.record(null, "TENANT_PROVISIONED", "tenant", tenantId,
                    Map.of("slug", request.slug(), "adminEmail", request.admin().email().toLowerCase()));
            return new ProvisionedTenant(tenantId, request.slug(), entity.id(), adminId);
        }));
    }

    public record ProvisionedTenant(UUID tenantId, String slug, UUID legalEntityId, UUID adminUserId) {
    }
}
