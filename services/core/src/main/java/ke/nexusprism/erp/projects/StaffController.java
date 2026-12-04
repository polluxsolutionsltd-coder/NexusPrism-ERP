package ke.nexusprism.erp.projects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The people who book time to projects, with their hourly cost and charge-out rates. */
@RestController
@RequestMapping("/api/v1/projects/staff")
public class StaffController {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;

    public StaffController(JdbcClient jdbc, LegalEntityRepository entities) {
        this.jdbc = jdbc;
        this.entities = entities;
    }

    public record Staff(UUID id, UUID legalEntityId, String code, String name, String jobTitle, BigDecimal costRate,
            BigDecimal chargeRate, UUID userId, String userName, boolean isActive) {
    }

    public record StaffRequest(@NotNull UUID entityId, @NotBlank String code, @NotBlank String name, String jobTitle,
            @NotNull BigDecimal costRate, BigDecimal chargeRate, UUID userId, Boolean isActive) {
    }

    public record UserOption(UUID id, String fullName, String email) {
    }

    static final String SELECT_SQL = """
            SELECT s.id, s.legal_entity_id, s.code, s.name, s.job_title, s.cost_rate, s.charge_rate, s.user_id,
                   u.full_name AS user_name, s.is_active
            FROM staff s LEFT JOIN users u ON u.id = s.user_id
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('projects.read') or hasAuthority('timesheets.record')")
    @Transactional(readOnly = true)
    public List<Staff> list(@RequestParam UUID entityId) {
        return jdbc.sql(SELECT_SQL + " WHERE s.legal_entity_id = :entity ORDER BY s.is_active DESC, s.name")
                .param("entity", entityId)
                .query(Staff.class)
                .list();
    }

    /** Sign-ins that a staff record can be tied to. */
    @GetMapping("/users")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional(readOnly = true)
    public List<UserOption> users() {
        return jdbc.sql("SELECT id, full_name, email FROM users WHERE status = 'ACTIVE' ORDER BY full_name")
                .query(UserOption.class)
                .list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Staff create(@Valid @RequestBody StaffRequest r) {
        entities.require(r.entityId());
        validate(r);
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    INSERT INTO staff (id, tenant_id, legal_entity_id, code, name, job_title, cost_rate, charge_rate,
                        user_id)
                    VALUES (:id, :tenant, :entity, :code, :name, :title, :cost, :charge, :user)
                    """)
                    .param("id", id)
                    .param("tenant", TenantContext.require())
                    .param("entity", r.entityId())
                    .param("code", r.code().trim().toUpperCase())
                    .param("name", r.name().trim())
                    .param("title", Delivery.blankToNull(r.jobTitle()))
                    .param("cost", r.costRate())
                    .param("charge", r.chargeRate())
                    .param("user", r.userId())
                    .update();
        } catch (DuplicateKeyException e) {
            throw duplicate(r);
        }
        return find(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Staff update(@PathVariable UUID id, @Valid @RequestBody StaffRequest r) {
        Staff current = find(id);
        validate(r);
        // Rates belong to projects; who the person is and whether they still work here belong to HR.
        boolean hrChange = !current.name().equals(r.name().trim())
                || !java.util.Objects.equals(current.jobTitle(), Delivery.blankToNull(r.jobTitle()))
                || !java.util.Objects.equals(current.userId(), r.userId())
                || (r.isActive() != null && r.isActive() != current.isActive());
        if (hrChange && !hasAuthority(ke.nexusprism.erp.security.Permissions.HR_MANAGE)) {
            throw new ke.nexusprism.erp.web.ApiException(HttpStatus.FORBIDDEN,
                    "Name, job title, sign-in and status are part of the employee record, which HR keeps."
                            + " Change the rates here, and ask HR for the rest from People > Employees");
        }
        try {
            jdbc.sql("""
                    UPDATE staff SET name = :name, job_title = :title, cost_rate = :cost, charge_rate = :charge,
                           user_id = :user, is_active = :active
                    WHERE id = :id
                    """)
                    .param("id", id)
                    .param("name", r.name().trim())
                    .param("title", Delivery.blankToNull(r.jobTitle()))
                    .param("cost", r.costRate())
                    .param("charge", r.chargeRate())
                    .param("user", r.userId())
                    .param("active", r.isActive() == null ? current.isActive() : r.isActive())
                    .update();
        } catch (DuplicateKeyException e) {
            throw duplicate(r);
        }
        return find(id);
    }

    private static boolean hasAuthority(String permission) {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> permission.equals(a.getAuthority()));
    }

    private static void validate(StaffRequest r) {
        if (!r.code().trim().toUpperCase().matches("^[A-Z0-9][A-Z0-9_.-]{0,19}$")) {
            throw Delivery.unprocessable("Use up to 20 letters, digits, dots, dashes or underscores for the code");
        }
        if (r.costRate().signum() < 0 || (r.chargeRate() != null && r.chargeRate().signum() < 0)) {
            throw Delivery.unprocessable("Rates cannot be negative");
        }
    }

    private static ApiException duplicate(StaffRequest r) {
        return new ApiException(HttpStatus.CONFLICT,
                "Another staff record already has code " + r.code().trim().toUpperCase() + " or that sign-in");
    }

    Staff find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE s.id = :id")
                .param("id", id)
                .query(Staff.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Staff record not found"));
    }
}
