package ke.nexusprism.erp.tenancy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Sets {@code app.current_tenant_id} on every connection handed out, and clears it when the
 * connection goes back to the pool. With no tenant in {@link TenantContext} the setting is
 * empty, and the row-level security policies then return no tenant rows at all.
 */
public class TenantAwareDataSource extends DelegatingDataSource {

    static final String SET_TENANT = "SELECT set_config('app.current_tenant_id', ?, false)";

    public TenantAwareDataSource(DataSource target) {
        super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return prepare(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return prepare(super.getConnection(username, password));
    }

    private Connection prepare(Connection connection) throws SQLException {
        try {
            apply(connection, TenantContext.current().map(UUID::toString).orElse(""));
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if ("close".equals(method.getName()) && !connection.isClosed()) {
                        try {
                            apply(connection, "");
                        } catch (SQLException ignored) {
                            // The pool validates connections, and the next borrower overwrites the setting anyway.
                        }
                    }
                    try {
                        return method.invoke(connection, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static void apply(Connection connection, String tenantId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SET_TENANT)) {
            statement.setString(1, tenantId);
            statement.execute();
        }
    }
}
