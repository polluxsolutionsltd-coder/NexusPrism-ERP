package ke.nexusprism.erp.identity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class RoleRepository {

    public static final String ADMIN = "ADMIN";
    public static final String VIEWER = "VIEWER";

    private static final String SELECT_SQL = """
            SELECT r.id, r.code, r.name, r.description, r.permissions, r.is_system, r.department,
                   r.reports_to_role_id, (SELECT h.name FROM roles h WHERE h.id = r.reports_to_role_id) AS reports_to_name,
                   (SELECT count(*) FROM user_roles ur JOIN users u ON u.id = ur.user_id
                     WHERE ur.role_id = r.id AND u.status = 'ACTIVE') AS users
            FROM roles r
            """;

    private final JdbcClient jdbc;

    public RoleRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates the built-in roles for a newly provisioned tenant and returns the ADMIN role id. */
    public UUID seedSystemRoles() {
        UUID adminId = null;
        for (BuiltInRoles.Definition d : BuiltInRoles.all()) {
            UUID id = insert(d.code(), d.name(), d.description(), d.permissions(), true);
            if (d.code().equals(ADMIN)) {
                adminId = id;
            }
        }
        BuiltInRoles.HIERARCHY.forEach((code, place) -> jdbc.sql("""
                UPDATE roles r SET department = :dept,
                       reports_to_role_id = (SELECT h.id FROM roles h WHERE h.code = :head)
                WHERE r.code = :code
                """)
                .param("dept", place.department())
                .param("head", place.reportsTo())
                .param("code", code)
                .update());
        return adminId;
    }

    public UUID insert(String code, String name, String description, List<String> permissions, boolean system) {
        return jdbc.sql("""
                INSERT INTO roles (tenant_id, code, name, description, permissions, is_system)
                VALUES (:tenant, :code, :name, :description, :perms, :system) RETURNING id
                """)
                .param("tenant", TenantContext.require())
                .param("code", code)
                .param("name", name)
                .param("description", description)
                .param("perms", permissions.stream().distinct().sorted().toArray(String[]::new))
                .param("system", system)
                .query(UUID.class)
                .single();
    }

    /** Sets a role's department and the role it reports to (null for a department head). */
    public void place(UUID id, String department, UUID reportsTo) {
        jdbc.sql("UPDATE roles SET department = :dept, reports_to_role_id = :head WHERE id = :id")
                .param("id", id)
                .param("dept", department)
                .param("head", reportsTo)
                .update();
    }

    /** Roles that report directly to this one. */
    public int subordinates(UUID id) {
        return jdbc.sql("SELECT count(*) FROM roles WHERE reports_to_role_id = :id").param("id", id)
                .query(Integer.class).single();
    }

    public void update(UUID id, String name, String description, List<String> permissions) {
        jdbc.sql("UPDATE roles SET name = :name, description = :description, permissions = :perms WHERE id = :id")
                .param("id", id)
                .param("name", name)
                .param("description", description)
                .param("perms", permissions.stream().distinct().sorted().toArray(String[]::new))
                .update();
    }

    public void delete(UUID id) {
        jdbc.sql("DELETE FROM roles WHERE id = :id").param("id", id).update();
    }

    /** Built-in roles first (administrator, viewer, then departments), then the organisation's own, by name. */
    public List<Role> findAll() {
        List<String> order = BuiltInRoles.all().stream().map(BuiltInRoles.Definition::code).toList();
        return jdbc.sql(SELECT_SQL).query((rs, n) -> map(rs)).list().stream()
                .sorted(java.util.Comparator
                        .comparingInt((Role r) -> order.contains(r.code()) ? order.indexOf(r.code()) : order.size())
                        .thenComparing(Role::name))
                .toList();
    }

    public Optional<Role> findById(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE r.id = :id").param("id", id).query((rs, n) -> map(rs)).optional();
    }

    public Optional<Role> findByCode(String code) {
        return jdbc.sql(SELECT_SQL + " WHERE r.code = :code").param("code", code).query((rs, n) -> map(rs)).optional();
    }

    /** People (active or not) who hold the role. */
    public int holders(UUID id) {
        return jdbc.sql("SELECT count(*) FROM user_roles WHERE role_id = :id").param("id", id)
                .query(Integer.class).single();
    }

    public List<UUID> findIdsByCodes(List<String> codes) {
        return jdbc.sql("SELECT id FROM roles WHERE code = ANY(:codes)")
                .param("codes", codes.toArray(String[]::new))
                .query(UUID.class)
                .list();
    }

    /** Every permission the given roles carry between them. */
    public List<String> permissionsOf(List<String> codes) {
        return jdbc.sql("SELECT DISTINCT p FROM roles, unnest(permissions) AS p WHERE code = ANY(:codes) ORDER BY p")
                .param("codes", codes.toArray(String[]::new))
                .query(String.class)
                .list();
    }

    private static Role map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Role(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("description"),
                List.of((String[]) rs.getArray("permissions").getArray()),
                rs.getBoolean("is_system"),
                rs.getInt("users"),
                rs.getString("department"),
                rs.getObject("reports_to_role_id", UUID.class),
                rs.getString("reports_to_name"));
    }

    /**
     * {@code users} counts the active people who hold the role. {@code reportsToId} is the role
     * it reports to within its department; null for a department head.
     */
    public record Role(UUID id, String code, String name, String description, List<String> permissions,
            boolean system, int users, String department, UUID reportsToId, String reportsToName) {
    }
}
