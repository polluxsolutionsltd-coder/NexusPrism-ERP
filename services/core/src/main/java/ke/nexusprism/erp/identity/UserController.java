package ke.nexusprism.erp.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class UserController {

    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder passwordEncoder;
    private final AuditService audit;

    public UserController(UserRepository users, RoleRepository roles, PasswordEncoder passwordEncoder, AuditService audit) {
        this.users = users;
        this.roles = roles;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
    }

    @GetMapping("/me")
    @Transactional(readOnly = true)
    public Me me() {
        UUID userId = AuthenticatedUser.userId();
        UserRepository.UserSummary user = users.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "User not found"));
        return new Me(user, users.permissions(userId), AuthenticatedUser.jwt().getClaimAsString("tenant_id"));
    }

    @GetMapping("/users")
    @PreAuthorize("hasAuthority('users.read')")
    @Transactional(readOnly = true)
    public List<UserRepository.UserSummary> list() {
        return users.findAll();
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('users.manage')")
    @Transactional
    public UserRepository.UserSummary create(@Valid @RequestBody CreateUser request) {
        List<UUID> roleIds = roles.findIdsByCodes(request.roles());
        if (roleIds.size() != request.roles().size()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Unknown role in " + request.roles());
        }
        UUID id = users.insert(request.email(), request.fullName(), passwordEncoder.encode(request.password()));
        users.assignRoles(id, roleIds);
        audit.record(AuthenticatedUser.userId(), "USER_CREATED", "user", id,
                Map.of("email", request.email().toLowerCase(), "roles", request.roles()));
        return users.findById(id).orElseThrow();
    }

    @GetMapping("/roles")
    @PreAuthorize("hasAuthority('roles.read')")
    @Transactional(readOnly = true)
    public List<RoleRepository.Role> roles() {
        return roles.findAll();
    }

    public record CreateUser(
            @NotBlank @Email String email,
            @NotBlank String fullName,
            @NotBlank @Size(min = 12, max = 128) String password,
            @NotEmpty List<@NotBlank String> roles) {
    }

    public record Me(UserRepository.UserSummary user, List<String> permissions, String tenantId) {
    }
}
