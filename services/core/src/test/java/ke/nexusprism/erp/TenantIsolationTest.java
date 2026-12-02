package ke.nexusprism.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ke.nexusprism.erp.tenancy.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Proves that tenants cannot see or write each other's data, and that the guarantee comes
 * from the database (row-level security), not from WHERE clauses in application code.
 */
class TenantIsolationTest extends ApiTestSupport {

    @Autowired
    JdbcClient jdbc;

    @Test
    void apiOnlyReturnsTheCallersTenant() throws Exception {
        Tenant a = provisionTenant("tenant-a");
        Tenant b = provisionTenant("tenant-b");

        mvc.perform(get("/api/v1/users").header("Authorization", bearer(loginAdmin(a))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[*].email", everyItem(endsWith(a.slug() + ".test"))));

        mvc.perform(get("/api/v1/audit-log").header("Authorization", bearer(loginAdmin(b))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].details", everyItem(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString(a.slug())))));
    }

    @Test
    void unfilteredQueriesOnlySeeTheCurrentTenant() throws Exception {
        Tenant a = provisionTenant("rls-a");
        Tenant b = provisionTenant("rls-b");

        // No WHERE clause at all: the database still filters to the current tenant.
        long seenByA = TenantContext.callAs(a.id(),
                () -> jdbc.sql("SELECT count(*) FROM users").query(Long.class).single());
        long bRowsSeenByA = TenantContext.callAs(a.id(),
                () -> jdbc.sql("SELECT count(*) FROM users WHERE tenant_id = :b").param("b", b.id()).query(Long.class).single());
        assertThat(seenByA).isEqualTo(1);
        assertThat(bRowsSeenByA).isZero();

        long tenantsVisibleToA = TenantContext.callAs(a.id(),
                () -> jdbc.sql("SELECT count(*) FROM tenants").query(Long.class).single());
        assertThat(tenantsVisibleToA).isEqualTo(1);
    }

    @Test
    void withNoTenantSetNothingIsVisible() throws Exception {
        provisionTenant("no-ctx");
        TenantContext.clear();
        for (String table : new String[] {"tenants", "legal_entities", "users", "roles", "user_roles", "audit_log"}) {
            long rows = jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
            assertThat(rows).as(table).isZero();
        }
    }

    @Test
    void writingRowsForAnotherTenantIsRefused() throws Exception {
        Tenant a = provisionTenant("write-a");
        Tenant b = provisionTenant("write-b");

        assertThatThrownBy(() -> TenantContext.callAs(a.id(), () -> jdbc.sql("""
                INSERT INTO legal_entities (tenant_id, code, name, base_currency, country_code)
                VALUES (:b, 'EVIL', 'Planted', 'KES', 'KE')
                """).param("b", b.id()).update()))
                .isInstanceOf(DataAccessException.class)
                .rootCause().hasMessageContaining("violates row-level security policy");

        int updated = TenantContext.callAs(a.id(),
                () -> jdbc.sql("UPDATE users SET full_name = 'hijacked' WHERE tenant_id = :b").param("b", b.id()).update());
        assertThat(updated).isZero();
    }

    @Test
    void auditLogIsAppendOnlyForTheAppRole() throws Exception {
        Tenant a = provisionTenant("append");
        assertThatThrownBy(() -> TenantContext.callAs(a.id(),
                () -> jdbc.sql("DELETE FROM audit_log").update()))
                .isInstanceOf(DataAccessException.class)
                .rootCause().hasMessageContaining("permission denied for table audit_log");
        assertThatThrownBy(() -> TenantContext.callAs(a.id(),
                () -> jdbc.sql("UPDATE audit_log SET action = 'X'").update()))
                .isInstanceOf(DataAccessException.class)
                .rootCause().hasMessageContaining("permission denied for table audit_log");
    }

    @Test
    void appDatabaseRoleCannotBypassRowLevelSecurity() {
        var role = jdbc.sql("SELECT rolsuper, rolbypassrls FROM pg_roles WHERE rolname = current_user")
                .query((rs, n) -> new boolean[] {rs.getBoolean(1), rs.getBoolean(2)})
                .single();
        assertThat(role[0]).as("app role is superuser").isFalse();
        assertThat(role[1]).as("app role has BYPASSRLS").isFalse();

        long unforced = jdbc.sql("""
                SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'public' AND c.relkind = 'r'
                  AND EXISTS (SELECT 1 FROM information_schema.columns col
                              WHERE col.table_name = c.relname AND col.column_name = 'tenant_id')
                  AND NOT (c.relrowsecurity AND c.relforcerowsecurity)
                """).query(Long.class).single();
        assertThat(unforced).as("tenant-scoped tables without FORCE ROW LEVEL SECURITY").isZero();
    }

    @Test
    void connectionsReturnedToThePoolCarryNoTenant() throws Exception {
        Tenant a = provisionTenant("pool");
        TenantContext.callAs(a.id(), () -> jdbc.sql("SELECT 1").query(Integer.class).single());
        String leftover = jdbc.sql("SELECT coalesce(current_setting('app.current_tenant_id', true), '')")
                .query(String.class).single();
        assertThat(leftover).isEmpty();
    }
}
