package ke.nexusprism.erp.security;

import java.util.List;

/** Permission codes carried in the JWT and checked with {@code hasAuthority(...)}. */
public final class Permissions {

    public static final String USERS_READ = "users.read";
    public static final String USERS_MANAGE = "users.manage";
    public static final String ENTITIES_READ = "entities.read";
    public static final String ENTITIES_MANAGE = "entities.manage";
    public static final String ROLES_READ = "roles.read";
    public static final String AUDIT_READ = "audit.read";

    public static final List<String> ALL =
            List.of(USERS_READ, USERS_MANAGE, ENTITIES_READ, ENTITIES_MANAGE, ROLES_READ, AUDIT_READ);

    public static final List<String> READ_ONLY = List.of(USERS_READ, ENTITIES_READ, ROLES_READ);

    private Permissions() {
    }
}
