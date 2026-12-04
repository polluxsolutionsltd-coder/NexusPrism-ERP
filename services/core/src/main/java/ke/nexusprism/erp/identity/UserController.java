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
import ke.nexusprism.erp.billing.SubscriptionService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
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
    private final SubscriptionService subscriptions;

    public UserController(UserRepository users, RoleRepository roles, PasswordEncoder passwordEncoder, AuditService audit,
            SubscriptionService subscriptions) {
        this.users = users;
        this.roles = roles;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
        this.subscriptions = subscriptions;
    }

    @GetMapping("/me")
    @Transactional(readOnly = true)
    public Me me() {
        UUID userId = AuthenticatedUser.userId();
        UserRepository.UserSummary user = users.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "User not found"));
        // Their own roles, with title, department, reporting line and job description, for their profile.
        List<MyRole> mine = roles.findAll().stream()
                .filter(r -> user.roles().contains(r.code()))
                .map(r -> new MyRole(r.code(), r.name(), r.description(), r.department(), r.reportsToName()))
                .toList();
        return new Me(user, users.permissions(userId), AuthenticatedUser.jwt().getClaimAsString("tenant_id"), mine);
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
        List<UUID> roleIds = roleIds(request.roles());
        RoleController.requireHeldByCaller(roles.permissionsOf(request.roles()));
        String email = request.email().trim().toLowerCase();
        if (users.findCredentials(email).isPresent()) {
            throw emailTaken(email);
        }
        subscriptions.requireRoomForUser();
        UUID id;
        try {
            id = users.insert(email, request.fullName().trim(), passwordEncoder.encode(request.password()));
        } catch (DuplicateKeyException e) {
            throw emailTaken(email);
        }
        users.assignRoles(id, roleIds);
        audit.record(AuthenticatedUser.userId(), "USER_CREATED", "user", id,
                Map.of("email", request.email().toLowerCase(), "roles", request.roles()));
        return users.findById(id).orElseThrow();
    }

    /** Changes a user's name, roles or status. Disabled users cannot sign in. */
    @PutMapping("/users/{id}")
    @PreAuthorize("hasAuthority('users.manage')")
    @Transactional
    public UserRepository.UserSummary update(@PathVariable UUID id, @Valid @RequestBody UpdateUser request) {
        UserRepository.UserSummary current = users.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "User not found"));
        String status = request.status() == null ? current.status() : request.status();
        if (!List.of("ACTIVE", "DISABLED").contains(status)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Status is ACTIVE or DISABLED");
        }
        List<UUID> roleIds = roleIds(request.roles());
        // Roles the user already has may stay; new ones may only carry access the caller has.
        RoleController.requireHeldByCaller(roles.permissionsOf(
                request.roles().stream().filter(r -> !current.roles().contains(r)).toList()));
        boolean self = id.equals(AuthenticatedUser.userId());
        boolean staysAdmin = "ACTIVE".equals(status) && request.roles().contains(RoleRepository.ADMIN);
        if (self && !"ACTIVE".equals(status)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "You cannot disable your own sign-in");
        }
        if (self && !staysAdmin && current.roles().contains(RoleRepository.ADMIN)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "You cannot remove your own administrator role. Ask another administrator to do it");
        }
        if (!staysAdmin && current.roles().contains(RoleRepository.ADMIN)
                && users.countActiveWithRole(RoleRepository.ADMIN, id) == 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Keep at least one active administrator");
        }
        if ("ACTIVE".equals(status) && !"ACTIVE".equals(current.status())) {
            subscriptions.requireRoomForUser();
        }
        users.update(id, request.fullName().trim(), status);
        users.replaceRoles(id, roleIds);
        audit.record(AuthenticatedUser.userId(), "USER_UPDATED", "user", id,
                Map.of("roles", request.roles(), "status", status));
        return users.findById(id).orElseThrow();
    }

    /** Sets a new password for a user, for example a temporary one after they forgot theirs. */
    @PostMapping("/users/{id}/password")
    @PreAuthorize("hasAuthority('users.manage')")
    @Transactional
    public UserRepository.UserSummary resetPassword(@PathVariable UUID id, @Valid @RequestBody NewPassword request) {
        users.findById(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "User not found"));
        users.setPassword(id, passwordEncoder.encode(request.password()));
        audit.record(AuthenticatedUser.userId(), "USER_PASSWORD_RESET", "user", id, Map.of());
        return users.findById(id).orElseThrow();
    }

    private List<UUID> roleIds(List<String> codes) {
        List<UUID> ids = roles.findIdsByCodes(codes);
        if (ids.size() != codes.stream().distinct().count()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Unknown role in " + codes);
        }
        return ids;
    }

    private static ApiException emailTaken(String email) {
        return new ApiException(HttpStatus.CONFLICT, "There is already a user with the email " + email
                + ". Each sign-in needs its own email address; to change that user, edit them in the users list");
    }

    public record CreateUser(
            @NotBlank @Email String email,
            @NotBlank String fullName,
            @NotBlank @Size(min = 12, max = 128) String password,
            @NotEmpty List<@NotBlank String> roles) {
    }

    public record UpdateUser(@NotBlank String fullName, @NotEmpty List<@NotBlank String> roles, String status) {
    }

    public record NewPassword(@NotBlank @Size(min = 12, max = 128) String password) {
    }

    public record MyRole(String code, String name, String jobDescription, String department, String reportsTo) {
    }

    public record Me(UserRepository.UserSummary user, List<String> permissions, String tenantId, List<MyRole> roles) {
    }
}
