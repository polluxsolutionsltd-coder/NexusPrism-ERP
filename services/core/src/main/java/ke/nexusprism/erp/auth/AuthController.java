package ke.nexusprism.erp.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.identity.UserRepository;
import ke.nexusprism.erp.security.TokenService;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private static final String INVALID = "Invalid tenant, email or password";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokens;
    private final AuditService audit;

    public AuthController(JdbcClient jdbc, TransactionTemplate tx, UserRepository users,
            PasswordEncoder passwordEncoder, TokenService tokens, AuditService audit) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.tokens = tokens;
        this.audit = audit;
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        UUID tenantId = jdbc.sql("SELECT resolve_tenant_id(:slug)")
                .param("slug", request.tenant())
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, INVALID));

        LoginResponse response = TenantContext.callAs(tenantId, () -> tx.execute(status -> {
            var credentials = users.findCredentials(request.email()).orElse(null);
            if (credentials == null
                    || !"ACTIVE".equals(credentials.status())
                    || !passwordEncoder.matches(request.password(), credentials.passwordHash())) {
                audit.record(credentials == null ? null : credentials.id(), "LOGIN_FAILED", "user",
                        credentials == null ? null : credentials.id(), Map.of("email", request.email().toLowerCase()));
                return null;
            }
            users.touchLastLogin(credentials.id());
            audit.record(credentials.id(), "LOGIN", "user", credentials.id(), Map.of());
            List<String> roles = users.roleCodes(credentials.id());
            List<String> permissions = users.permissions(credentials.id());
            var token = tokens.issue(tenantId, credentials.id(), credentials.email(), roles, permissions);
            return new LoginResponse(token.accessToken(), "Bearer", token.expiresAt(), tenantId, roles, permissions);
        }));
        if (response == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, INVALID);
        }
        return response;
    }

    public record LoginRequest(@NotBlank String tenant, @NotBlank String email, @NotBlank String password) {
    }

    public record LoginResponse(String accessToken, String tokenType, Instant expiresAt, UUID tenantId,
            List<String> roles, List<String> permissions) {
    }
}
