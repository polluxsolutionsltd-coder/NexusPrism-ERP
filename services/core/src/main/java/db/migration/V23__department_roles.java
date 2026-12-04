package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import ke.nexusprism.erp.identity.BuiltInRoles;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Gives every existing organisation the department roles new organisations start with
 * ({@link BuiltInRoles}), and names and describes the administrator and viewer roles.
 * Roles an organisation already has are left as they are.
 */
public class V23__department_roles extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        Connection c = context.getConnection();
        List<String> tenants = new ArrayList<>();
        try (var st = c.createStatement(); var rs = st.executeQuery("SELECT id::text FROM tenants")) {
            while (rs.next()) {
                tenants.add(rs.getString(1));
            }
        }
        for (String tenant : tenants) {
            try (PreparedStatement set = c.prepareStatement("SELECT set_config('app.current_tenant_id', ?, true)")) {
                set.setString(1, tenant);
                set.execute();
            }
            for (BuiltInRoles.Definition role : List.of(BuiltInRoles.ADMIN, BuiltInRoles.VIEWER)) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE roles SET name = ?, description = ? WHERE code = ? AND is_system")) {
                    ps.setString(1, role.name());
                    ps.setString(2, role.description());
                    ps.setString(3, role.code());
                    ps.executeUpdate();
                }
            }
            for (BuiltInRoles.Definition role : BuiltInRoles.DEPARTMENTS) {
                try (PreparedStatement ps = c.prepareStatement("""
                        INSERT INTO roles (tenant_id, code, name, description, permissions, is_system)
                        VALUES (CAST(? AS uuid), ?, ?, ?, ?, true)
                        ON CONFLICT (tenant_id, code) DO NOTHING
                        """)) {
                    ps.setString(1, tenant);
                    ps.setString(2, role.code());
                    ps.setString(3, role.name());
                    ps.setString(4, role.description());
                    ps.setArray(5, c.createArrayOf("text", role.permissions().toArray()));
                    ps.executeUpdate();
                }
            }
        }
        try (PreparedStatement set = c.prepareStatement("SELECT set_config('app.current_tenant_id', '', true)")) {
            set.execute();
        }
    }
}
