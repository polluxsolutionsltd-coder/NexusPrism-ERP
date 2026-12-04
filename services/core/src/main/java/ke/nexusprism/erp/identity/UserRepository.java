package ke.nexusprism.erp.identity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public UUID insert(String email, String fullName, String passwordHash) {
        return jdbc.sql("""
                INSERT INTO users (tenant_id, email, full_name, password_hash)
                VALUES (:tenant, :email, :name, :hash) RETURNING id
                """)
                .param("tenant", TenantContext.require())
                .param("email", email.toLowerCase())
                .param("name", fullName)
                .param("hash", passwordHash)
                .query(UUID.class)
                .single();
    }

    public void assignRoles(UUID userId, List<UUID> roleIds) {
        for (UUID roleId : roleIds) {
            jdbc.sql("INSERT INTO user_roles (tenant_id, user_id, role_id) VALUES (:tenant, :user, :role)")
                    .param("tenant", TenantContext.require())
                    .param("user", userId)
                    .param("role", roleId)
                    .update();
        }
    }

    public void update(UUID id, String fullName, String status) {
        jdbc.sql("UPDATE users SET full_name = :name, status = :status WHERE id = :id")
                .param("id", id)
                .param("name", fullName)
                .param("status", status)
                .update();
    }

    public void replaceRoles(UUID userId, List<UUID> roleIds) {
        jdbc.sql("DELETE FROM user_roles WHERE user_id = :user").param("user", userId).update();
        assignRoles(userId, roleIds);
    }

    public void setPassword(UUID id, String passwordHash) {
        jdbc.sql("UPDATE users SET password_hash = :hash WHERE id = :id")
                .param("id", id)
                .param("hash", passwordHash)
                .update();
    }

    /** Active users holding the given role, other than the one named. */
    public int countActiveWithRole(String roleCode, UUID except) {
        return jdbc.sql("""
                SELECT count(DISTINCT u.id) FROM users u
                JOIN user_roles ur ON ur.user_id = u.id JOIN roles r ON r.id = ur.role_id
                WHERE r.code = :code AND u.status = 'ACTIVE' AND u.id <> :except
                """)
                .param("code", roleCode)
                .param("except", except)
                .query(Integer.class)
                .single();
    }

    public Optional<Credentials> findCredentials(String email) {
        return jdbc.sql("SELECT id, email, password_hash, status FROM users WHERE email = :email")
                .param("email", email.toLowerCase())
                .query(Credentials.class)
                .optional();
    }

    public void touchLastLogin(UUID userId) {
        jdbc.sql("UPDATE users SET last_login_at = now() WHERE id = :id").param("id", userId).update();
    }

    public List<String> roleCodes(UUID userId) {
        return jdbc.sql("""
                SELECT r.code FROM user_roles ur JOIN roles r ON r.id = ur.role_id
                WHERE ur.user_id = :user ORDER BY r.code
                """)
                .param("user", userId)
                .query(String.class)
                .list();
    }

    public List<String> permissions(UUID userId) {
        return jdbc.sql("""
                SELECT DISTINCT p FROM user_roles ur JOIN roles r ON r.id = ur.role_id,
                       unnest(r.permissions) AS p
                WHERE ur.user_id = :user ORDER BY p
                """)
                .param("user", userId)
                .query(String.class)
                .list();
    }

    public List<UserSummary> findAll() {
        return jdbc.sql("""
                SELECT u.id, u.email, u.full_name, u.status, u.last_login_at,
                       coalesce(array_agg(r.code ORDER BY r.code) FILTER (WHERE r.code IS NOT NULL), '{}') AS roles
                FROM users u
                LEFT JOIN user_roles ur ON ur.user_id = u.id
                LEFT JOIN roles r ON r.id = ur.role_id
                GROUP BY u.id ORDER BY u.email
                """)
                .query((rs, n) -> new UserSummary(
                        rs.getObject("id", UUID.class),
                        rs.getString("email"),
                        rs.getString("full_name"),
                        rs.getString("status"),
                        rs.getObject("last_login_at", java.time.OffsetDateTime.class),
                        List.of((String[]) rs.getArray("roles").getArray())))
                .list();
    }

    public Optional<UserSummary> findById(UUID id) {
        return findAll().stream().filter(u -> u.id().equals(id)).findFirst();
    }

    public record Credentials(UUID id, String email, String passwordHash, String status) {
    }

    public record UserSummary(UUID id, String email, String fullName, String status,
            java.time.OffsetDateTime lastLoginAt, List<String> roles) {
    }
}
