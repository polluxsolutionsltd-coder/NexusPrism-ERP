package ke.nexusprism.erp.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;

/** Copies the tenant_id claim of a verified token into {@link TenantContext} for the request. */
public class TenantContextFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        try {
            if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
                TenantContext.set(UUID.fromString(jwt.getClaimAsString("tenant_id")));
            }
            chain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }
}
