package ke.nexusprism.erp.security;

import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

/** Convenience accessors for the signed-in user's claims. */
public final class AuthenticatedUser {

    private AuthenticatedUser() {
    }

    public static Jwt jwt() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            return jwt;
        }
        throw new IllegalStateException("No authenticated user");
    }

    public static UUID userId() {
        return UUID.fromString(jwt().getSubject());
    }

    /** The permissions the signed-in user's token carries. */
    public static java.util.Set<String> permissions() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return java.util.Set.of();
        }
        return authentication.getAuthorities().stream()
                .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public static UUID userIdOrNull() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            return UUID.fromString(jwt.getSubject());
        }
        return null;
    }
}
