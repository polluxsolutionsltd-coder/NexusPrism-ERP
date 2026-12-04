package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import ke.nexusprism.erp.identity.BuiltInRoles;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Adds the subordinate roles an organisation does not have yet (accounts assistant, HR officer,
 * site supervisor, sales manager, storekeeper) and places the built-in roles in their departments
 * under their heads, from {@link BuiltInRoles}. Roles an organisation created itself, and any role
 * already placed, are left alone. Two roles whose meaning narrowed are renamed, but only if
 * their name is still the original one.
 */
public class V29__role_hierarchy extends BaseJavaMigration {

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
            for (String[] rename : List.of(new String[] {"SALES", "Sales", "Sales executive"},
                    new String[] {"PROCUREMENT", "Procurement and stores", "Procurement manager"})) {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE roles SET name = ? WHERE code = ? AND name = ? AND is_system")) {
                    ps.setString(1, rename[2]);
                    ps.setString(2, rename[0]);
                    ps.setString(3, rename[1]);
                    ps.executeUpdate();
                }
            }
            for (Map.Entry<String, BuiltInRoles.Place> e : BuiltInRoles.HIERARCHY.entrySet()) {
                try (PreparedStatement ps = c.prepareStatement("""
                        UPDATE roles r SET department = ?,
                               reports_to_role_id = (SELECT h.id FROM roles h WHERE h.code = ?)
                        WHERE r.code = ? AND r.is_system AND r.department IS NULL
                        """)) {
                    ps.setString(1, e.getValue().department());
                    ps.setString(2, e.getValue().reportsTo());
                    ps.setString(3, e.getKey());
                    ps.executeUpdate();
                }
            }
        }
        try (PreparedStatement set = c.prepareStatement("SELECT set_config('app.current_tenant_id', '', true)")) {
            set.execute();
        }
    }
}
