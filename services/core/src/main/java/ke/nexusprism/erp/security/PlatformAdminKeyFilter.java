package ke.nexusprism.erp.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Guards /api/v1/platform/** with a shared key until a proper platform-operator login exists.
 */
public class PlatformAdminKeyFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Platform-Admin-Key";

    private final byte[] expectedKey;

    public PlatformAdminKeyFilter(String platformAdminKey) {
        this.expectedKey = platformAdminKey.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/v1/platform/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String supplied = request.getHeader(HEADER);
        if (supplied == null
                || !MessageDigest.isEqual(expectedKey, supplied.getBytes(StandardCharsets.UTF_8))) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Platform admin key required");
            return;
        }
        chain.doFilter(request, response);
    }
}
