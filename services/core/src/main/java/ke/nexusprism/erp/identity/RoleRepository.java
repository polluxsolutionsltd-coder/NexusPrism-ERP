package ke.nexusprism.erp.identity;

import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.security.Permissions;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class RoleRepository {

    public static final String ADMIN = "ADMIN";
    public static final String VIEWER = "VIEWER";

    private final JdbcClient jdbc;

    public RoleRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates the built-in roles for a newly provisioned tenant and returns the ADMIN role id. */
    public UUID seedSystemRoles() {
        UUID adminId = insert(ADMIN, "Administrator", Permissions.ALL);
        insert(VIEWER, "Read-only viewer", Permissions.READ_ONLY);
        return adminId;
    }

    private UUID insert(String code, String name, List<String> permissions) {
        return jdbc.sql("""
                INSERT INTO roles (tenant_id, code, name, permissions, is_system)
                VALUES (:tenant, :code, :name, :perms, true) RETURNING id
                """)
                .param("tenant", TenantContext.require())
                .param("code", code)
                .param("name", name)
                .param("perms", permissions.toArray(String[]::new))
                .query(UUID.class)
                .single();
    }

    public List<Role> findAll() {
        return jdbc.sql("SELECT id, code, name, permissions, is_system FROM roles ORDER BY code")
                .query((rs, n) -> new Role(
                        rs.getObject("id", UUID.class),
                        rs.getString("code"),
                        rs.getString("name"),
                        List.of((String[]) rs.getArray("permissions").getArray()),
                        rs.getBoolean("is_system")))
                .list();
    }

    public List<UUID> findIdsByCodes(List<String> codes) {
        return jdbc.sql("SELECT id FROM roles WHERE code = ANY(:codes)")
                .param("codes", codes.toArray(String[]::new))
                .query(UUID.class)
                .list();
    }

    public record Role(UUID id, String code, String name, List<String> permissions, boolean system) {
    }
}
