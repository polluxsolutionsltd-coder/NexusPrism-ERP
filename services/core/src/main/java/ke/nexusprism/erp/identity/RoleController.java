package ke.nexusprism.erp.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.security.PermissionCatalog;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Roles and what each may do. Each organisation starts with one role per department
 * ({@link BuiltInRoles}); administrators can change those and add their own. The
 * administrator role always has every permission and cannot be changed.
 */
@RestController
@RequestMapping("/api/v1")
public class RoleController {

    private final RoleRepository roles;
    private final AuditService audit;

    public RoleController(RoleRepository roles, AuditService audit) {
        this.roles = roles;
        this.audit = audit;
    }

    /** Every permission, grouped by part of the ERP, with plain-language labels. Anyone signed in may read it. */
    @GetMapping("/permissions")
    @PreAuthorize("isAuthenticated()")
    public List<PermissionCatalog.Module> permissions() {
        return PermissionCatalog.MODULES;
    }

    @GetMapping("/roles")
    @PreAuthorize("hasAuthority('roles.read')")
    @Transactional(readOnly = true)
    public List<RoleRepository.Role> list() {
        return roles.findAll();
    }

    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('roles.manage')")
    @Transactional
    public RoleRepository.Role create(@Valid @RequestBody RoleRequest r) {
        String code = r.code() == null || r.code().isBlank() ? codeFrom(r.name()) : r.code().trim().toUpperCase();
        if (!code.matches("^[A-Z0-9_]{2,40}$")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Use 2 to 40 capital letters, digits or underscores for the role code, e.g. SITE_SUPERVISOR");
        }
        List<String> perms = checkedPermissions(r.permissions(), List.of());
        UUID id;
        try {
            id = roles.insert(code, r.name().trim(), blankToNull(r.description()), perms, false);
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "There is already a role with the code " + code
                    + ". Pick another name or code, or edit that role");
        }
        place(id, r);
        audit.record(AuthenticatedUser.userId(), "ROLE_CREATED", "role", id, Map.of("code", code, "permissions", perms));
        return roles.findById(id).orElseThrow();
    }

    /** Renames a role, rewords its description or changes what it may do. Takes effect at each holder's next sign-in. */
    @PutMapping("/roles/{id}")
    @PreAuthorize("hasAuthority('roles.manage')")
    @Transactional
    public RoleRepository.Role update(@PathVariable UUID id, @Valid @RequestBody RoleRequest r) {
        RoleRepository.Role current = find(id);
        List<String> perms;
        if (current.code().equals(RoleRepository.ADMIN)) {
            // Its title, job description and department can change, never its access.
            if (!new java.util.HashSet<>(r.permissions()).equals(new java.util.HashSet<>(current.permissions()))) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "The group administrator role always has full access and cannot be narrowed."
                                + " To give someone less, give them a department role instead");
            }
            perms = current.permissions();
        } else {
            // Someone may take away access they do not hold themselves, but never grant it.
            perms = checkedPermissions(r.permissions(), current.permissions());
        }
        roles.update(id, r.name().trim(), blankToNull(r.description()), perms);
        place(id, r);
        List<String> kept = perms;
        List<String> added = kept.stream().filter(p -> !current.permissions().contains(p)).toList();
        List<String> removed = current.permissions().stream().filter(p -> !kept.contains(p)).toList();
        audit.record(AuthenticatedUser.userId(), "ROLE_UPDATED", "role", id,
                Map.of("code", current.code(), "added", added, "removed", removed));
        return roles.findById(id).orElseThrow();
    }

    @DeleteMapping("/roles/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('roles.manage')")
    @Transactional
    public void delete(@PathVariable UUID id) {
        RoleRepository.Role current = find(id);
        if (current.system()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Built-in roles cannot be removed. You can change what they may do instead");
        }
        if (roles.subordinates(id) > 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Other roles report to " + current.name()
                    + ". Move them under another role first");
        }
        int holders = roles.holders(id);
        if (holders > 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, holders + (holders == 1 ? " person still has" : " people still have")
                    + " the " + current.name() + " role. Give them another role first");
        }
        roles.delete(id);
        audit.record(AuthenticatedUser.userId(), "ROLE_DELETED", "role", id, Map.of("code", current.code()));
    }

    /** Puts a role in its department under the role it reports to, refusing loops. */
    private void place(UUID id, RoleRequest r) {
        UUID head = r.reportsToId();
        if (head != null) {
            if (head.equals(id)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "A role cannot report to itself");
            }
            RoleRepository.Role up = roles.findById(head)
                    .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The role it reports to was not found"));
            // Walk up the chain: this role must not appear above itself.
            for (int depth = 0; up.reportsToId() != null && depth < 50; depth++) {
                if (up.reportsToId().equals(id)) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, up.name()
                            + " already reports (directly or through others) to this role, so it cannot also be its head");
                }
                up = roles.findById(up.reportsToId()).orElseThrow();
            }
        }
        roles.place(id, blankToNull(r.department()), head);
    }

    private RoleRepository.Role find(UUID id) {
        return roles.findById(id).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Role not found"));
    }

    private static List<String> checkedPermissions(List<String> requested, List<String> already) {
        List<String> unknown = requested.stream().filter(p -> !PermissionCatalog.CODES.contains(p)).toList();
        if (!unknown.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Unknown permission " + String.join(", ", unknown));
        }
        requireHeldByCaller(requested.stream().filter(p -> !already.contains(p)).toList());
        return requested.stream().distinct().sorted().toList();
    }

    /** Stops anyone handing out access they do not have themselves. */
    static void requireHeldByCaller(Collection<String> permissions) {
        Set<String> mine = AuthenticatedUser.permissions();
        List<String> missing = new ArrayList<>(permissions.stream().filter(p -> !mine.contains(p)).distinct().toList());
        if (!missing.isEmpty()) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "You can only give access you have yourself. You do not have: " + String.join(", ", missing));
        }
    }

    static String codeFrom(String name) {
        String code = name.trim().toUpperCase().replaceAll("[^A-Z0-9]+", "_").replaceAll("^_+|_+$", "");
        return code.length() > 40 ? code.substring(0, 40) : code;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** {@code description} is the job description; {@code reportsToId} is empty for a department head. */
    public record RoleRequest(String code, @NotBlank @Size(max = 80) String name, @Size(max = 1000) String description,
            @NotEmpty List<@NotBlank String> permissions, @Size(max = 80) String department, UUID reportsToId) {
    }
}
