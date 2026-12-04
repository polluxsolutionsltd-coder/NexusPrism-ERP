package ke.nexusprism.erp.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Signs in product platforms on /api/v1/ingest/** with an integration key sent in the
 * {@value #HEADER} header. A key looks like {@code npk_<prefix>_<secret>}; the prefix finds
 * it, the SHA-256 of the whole key must match, and it must not be revoked. The request then
 * runs in the key's tenant with the single authority {@value #AUTHORITY}.
 */
public class IntegrationKeyFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Api-Key";
    public static final String AUTHORITY = "integration.ingest";
    static final Pattern FORMAT = Pattern.compile("^npk_([a-z0-9]{10})_([A-Za-z0-9]{32})$");

    /** Who is calling: the key, and the company it sends events for. */
    public record Principal(UUID keyId, UUID tenantId, UUID legalEntityId) {
    }

    private record Found(UUID tenantId, UUID keyId, UUID legalEntityId, String keyHash, boolean revoked) {
    }

    private final JdbcClient jdbc;

    public IntegrationKeyFilter(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/v1/ingest/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String supplied = request.getHeader(HEADER);
        Matcher m = supplied == null ? null : FORMAT.matcher(supplied.trim());
        if (m == null || !m.matches()) {
            reject(response);
            return;
        }
        Found found = jdbc.sql("SELECT tenant_id, key_id, legal_entity_id, key_hash, revoked FROM resolve_integration_key(:p)")
                .param("p", m.group(1))
                .query(Found.class)
                .optional()
                .orElse(null);
        if (found == null || found.revoked()
                || !MessageDigest.isEqual(found.keyHash().getBytes(StandardCharsets.US_ASCII),
                        sha256(supplied.trim()).getBytes(StandardCharsets.US_ASCII))) {
            reject(response);
            return;
        }
        try {
            TenantContext.set(found.tenantId());
            jdbc.sql("UPDATE integration_keys SET last_used_at = now() WHERE id = :id AND"
                            + " (last_used_at IS NULL OR last_used_at < now() - interval '1 minute')")
                    .param("id", found.keyId()).update();
            var auth = new UsernamePasswordAuthenticationToken(
                    new Principal(found.keyId(), found.tenantId(), found.legalEntityId()), null,
                    List.of(new SimpleGrantedAuthority(AUTHORITY)));
            SecurityContextHolder.getContext().setAuthentication(auth);
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
            TenantContext.clear();
        }
    }

    private static void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/problem+json");
        response.getWriter().write("{\"status\":401,\"detail\":\"A valid integration key is needed in the "
                + HEADER + " header\"}");
    }

    public static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
