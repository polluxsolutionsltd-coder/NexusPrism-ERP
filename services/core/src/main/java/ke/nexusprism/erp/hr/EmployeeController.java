package ke.nexusprism.erp.hr;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Employee records and their certifications. These are the staff records that project
 * delivery uses for timesheets, with HR details added. Pay is not part of this record.
 */
@RestController
@RequestMapping("/api/v1/hr")
public class EmployeeController {

    static final Set<String> TYPES = Set.of("PERMANENT", "CONTRACT", "CASUAL", "INTERN", "CONSULTANT");

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AuditService audit;
    private final LeaveController leave;

    public EmployeeController(JdbcClient jdbc, LegalEntityRepository entities, AuditService audit,
            LeaveController leave) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.audit = audit;
        this.leave = leave;
    }

    public record Employee(UUID id, UUID legalEntityId, String code, String name, String jobTitle,
            String employmentType, String department, String nationalId, String kraPin, String nssfNumber,
            String shifNumber, LocalDate dateOfBirth, String gender, String phone, String email, String address,
            String nextOfKin, String nextOfKinPhone, LocalDate hireDate, LocalDate endDate, String endReason,
            UUID managerId, String managerName, UUID userId, String userName, boolean isActive,
            int certificationsDue) {
    }

    public record EmployeeRequest(@NotNull UUID entityId, @NotBlank String code, @NotBlank String name,
            String jobTitle, String employmentType, String department, String nationalId, String kraPin,
            String nssfNumber, String shifNumber, LocalDate dateOfBirth, String gender, String phone, String email,
            String address, String nextOfKin, String nextOfKinPhone, LocalDate hireDate, LocalDate endDate,
            String endReason, UUID managerId, UUID userId) {
    }

    public record Certification(UUID id, UUID staffId, String staffCode, String staffName, String name, String issuer,
            String number, LocalDate issuedOn, LocalDate expiresOn, String notes, String state) {
    }

    public record CertificationRequest(@NotBlank String name, String issuer, String number, LocalDate issuedOn,
            LocalDate expiresOn, String notes) {
    }

    public record EmployeeDetail(Employee employee, List<Certification> certifications,
            List<LeaveController.Balance> balances, List<LeaveController.Request> leave) {
    }

    /** Certifications that expire within this many days are flagged as due. */
    static final int DUE_DAYS = 60;

    static final String SELECT_SQL = """
            SELECT s.id, s.legal_entity_id, s.code, s.name, s.job_title, s.employment_type, s.department,
                   s.national_id, s.kra_pin, s.nssf_number, s.shif_number, s.date_of_birth, s.gender, s.phone,
                   s.email, s.address, s.next_of_kin, s.next_of_kin_phone, s.hire_date, s.end_date, s.end_reason,
                   s.manager_id, m.name AS manager_name, s.user_id, u.full_name AS user_name, s.is_active,
                   (SELECT count(*) FROM staff_certifications c
                     WHERE c.staff_id = s.id AND c.expires_on <= current_date + %d) AS certifications_due
            FROM staff s
            LEFT JOIN staff m ON m.id = s.manager_id
            LEFT JOIN users u ON u.id = s.user_id
            """.formatted(DUE_DAYS);

    static final String CERT_SQL = """
            SELECT c.id, c.staff_id, s.code AS staff_code, s.name AS staff_name, c.name, c.issuer, c.number,
                   c.issued_on, c.expires_on, c.notes,
                   CASE WHEN c.expires_on IS NULL THEN 'NO_EXPIRY'
                        WHEN c.expires_on < current_date THEN 'EXPIRED'
                        WHEN c.expires_on <= current_date + %d THEN 'EXPIRING'
                        ELSE 'VALID' END AS state
            FROM staff_certifications c JOIN staff s ON s.id = c.staff_id
            """.formatted(DUE_DAYS);

    @GetMapping("/employees")
    @PreAuthorize("hasAuthority('hr.read')")
    @Transactional(readOnly = true)
    public List<Employee> list(@RequestParam UUID entityId, @RequestParam(required = false) Boolean active) {
        return jdbc.sql(SELECT_SQL + """
                WHERE s.legal_entity_id = :entity AND (CAST(:active AS boolean) IS NULL OR s.is_active = :active)
                ORDER BY s.is_active DESC, s.name
                """)
                .param("entity", entityId)
                .param("active", active)
                .query(Employee.class)
                .list();
    }

    @GetMapping("/employees/{id}")
    @PreAuthorize("hasAuthority('hr.read')")
    @Transactional(readOnly = true)
    public EmployeeDetail get(@PathVariable UUID id, @RequestParam(required = false) Integer year) {
        return detail(find(id), year == null ? LocalDate.now().getYear() : year);
    }

    EmployeeDetail detail(Employee e, int year) {
        return new EmployeeDetail(e, certifications(e.id()), leave.balances(e.id(), year), leave.requestsOf(e.id(), year));
    }

    @PostMapping("/employees")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public EmployeeDetail create(@Valid @RequestBody EmployeeRequest r) {
        entities.require(r.entityId());
        validate(r, null);
        UUID id = UUID.randomUUID();
        try {
            // A new employee starts with no hourly cost; project managers set rates under Staff and rates.
            jdbc.sql("""
                    INSERT INTO staff (id, tenant_id, legal_entity_id, code, name, cost_rate, is_active)
                    VALUES (:id, :tenant, :entity, :code, :name, 0, true)
                    """)
                    .param("id", id)
                    .param("tenant", TenantContext.require())
                    .param("entity", r.entityId())
                    .param("code", code(r))
                    .param("name", r.name().trim())
                    .update();
            write(id, r);
        } catch (DuplicateKeyException e) {
            throw duplicate(r);
        }
        audit.record(AuthenticatedUser.userId(), "EMPLOYEE_CREATED", "staff", id, Map.of("code", code(r)));
        return detail(find(id), LocalDate.now().getYear());
    }

    @PutMapping("/employees/{id}")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public EmployeeDetail update(@PathVariable UUID id, @Valid @RequestBody EmployeeRequest r) {
        Employee current = find(id);
        apply(current, r);
        audit.record(AuthenticatedUser.userId(), "EMPLOYEE_UPDATED", "staff", id, Map.of("code", current.code()));
        return detail(find(id), LocalDate.now().getYear());
    }

    /** Checks and saves a changed record; used for HR's own edits and for change requests HR approves. */
    void apply(Employee current, EmployeeRequest r) {
        UUID id = current.id();
        if (!current.legalEntityId().equals(r.entityId())) {
            throw Hr.unprocessable("An employee cannot be moved to another company");
        }
        validate(r, id);
        try {
            write(id, r);
        } catch (DuplicateKeyException e) {
            throw duplicate(r);
        }
        if (current.endDate() == null && r.endDate() != null) {
            audit.record(AuthenticatedUser.userId(), "EMPLOYEE_LEFT", "staff", id,
                    Map.of("endDate", r.endDate().toString(), "reason", String.valueOf(r.endReason())));
        }
    }

    private void write(UUID id, EmployeeRequest r) {
        // Someone who has left is no longer active; setting the leaving date back clears it.
        jdbc.sql("""
                UPDATE staff SET name = :name, job_title = :title, employment_type = :type, department = :dept,
                       national_id = :nid, kra_pin = :pin, nssf_number = :nssf, shif_number = :shif,
                       date_of_birth = :dob, gender = :gender, phone = :phone, email = :email, address = :address,
                       next_of_kin = :kin, next_of_kin_phone = :kinPhone, hire_date = :hired, end_date = :ended,
                       end_reason = :reason, manager_id = :manager, user_id = :user,
                       is_active = (CAST(:ended AS date) IS NULL OR CAST(:ended AS date) >= current_date)
                WHERE id = :id
                """)
                .param("id", id)
                .param("name", r.name().trim())
                .param("title", Hr.blankToNull(r.jobTitle()))
                .param("type", r.employmentType() == null ? "PERMANENT" : r.employmentType())
                .param("dept", Hr.blankToNull(r.department()))
                .param("nid", Hr.blankToNull(r.nationalId()))
                .param("pin", r.kraPin() == null || r.kraPin().isBlank() ? null : r.kraPin().trim().toUpperCase())
                .param("nssf", Hr.blankToNull(r.nssfNumber()))
                .param("shif", Hr.blankToNull(r.shifNumber()))
                .param("dob", r.dateOfBirth())
                .param("gender", Hr.blankToNull(r.gender()))
                .param("phone", Hr.blankToNull(r.phone()))
                .param("email", Hr.blankToNull(r.email()))
                .param("address", Hr.blankToNull(r.address()))
                .param("kin", Hr.blankToNull(r.nextOfKin()))
                .param("kinPhone", Hr.blankToNull(r.nextOfKinPhone()))
                .param("hired", r.hireDate())
                .param("ended", r.endDate())
                .param("reason", Hr.blankToNull(r.endReason()))
                .param("manager", r.managerId())
                .param("user", r.userId())
                .update();
    }

    void validate(EmployeeRequest r, UUID self) {
        if (!code(r).matches("^[A-Z0-9][A-Z0-9_.-]{0,19}$")) {
            throw Hr.unprocessable("Use up to 20 letters, digits, dots, dashes or underscores for the staff number");
        }
        if (r.employmentType() != null && !TYPES.contains(r.employmentType())) {
            throw Hr.unprocessable("Unknown employment type " + r.employmentType());
        }
        if (r.gender() != null && !r.gender().isBlank() && !Set.of("FEMALE", "MALE").contains(r.gender())) {
            throw Hr.unprocessable("Gender is FEMALE or MALE, or left blank");
        }
        // The KRA PIN format is checked for Kenyan companies; elsewhere this field holds the local tax number.
        boolean kenya = r.entityId() == null || entities.findById(r.entityId())
                .map(e -> e.countryCode().equals("KE")).orElse(true);
        if (kenya && r.kraPin() != null && !r.kraPin().isBlank()
                && !r.kraPin().trim().toUpperCase().matches("^[AP][0-9]{9}[A-Z]$")) {
            throw Hr.unprocessable("A KRA PIN looks like A123456789Z");
        }
        if (r.kraPin() != null && r.kraPin().trim().length() > 30) {
            throw Hr.unprocessable("The tax number is too long");
        }
        if (r.hireDate() != null && r.endDate() != null && r.endDate().isBefore(r.hireDate())) {
            throw Hr.unprocessable("The leaving date is before the start date");
        }
        if (r.endDate() != null && Hr.blankToNull(r.endReason()) == null) {
            throw Hr.unprocessable("Give a reason for leaving, such as resignation or end of contract");
        }
        if (r.dateOfBirth() != null && r.dateOfBirth().isAfter(LocalDate.now().minusYears(15))) {
            throw Hr.unprocessable("Check the date of birth: employees must be at least 15");
        }
        if (r.userId() != null) {
            // A sign-in belongs to one person, so it links to at most one employee per company.
            jdbc.sql("""
                    SELECT name FROM staff WHERE legal_entity_id = :entity AND user_id = :user
                    AND (CAST(:self AS uuid) IS NULL OR id <> CAST(:self AS uuid))
                    """)
                    .param("entity", r.entityId())
                    .param("user", r.userId())
                    .param("self", self)
                    .query(String.class)
                    .optional()
                    .ifPresent(other -> {
                        throw new ApiException(HttpStatus.CONFLICT, "That sign-in is already linked to " + other
                                + ". Each employee needs their own sign-in: create a new user for this employee,"
                                + " or leave Sign-in as Not linked");
                    });
        }
        if (r.managerId() != null) {
            if (r.managerId().equals(self)) {
                throw Hr.unprocessable("Someone cannot report to themselves");
            }
            Employee m = find(r.managerId());
            if (!m.legalEntityId().equals(r.entityId())) {
                throw Hr.unprocessable("The manager must work for the same company");
            }
        }
    }

    private static String code(EmployeeRequest r) {
        return r.code().trim().toUpperCase();
    }

    private static ApiException duplicate(EmployeeRequest r) {
        return new ApiException(HttpStatus.CONFLICT, "Another employee already has staff number " + code(r)
                + ", that ID number, KRA PIN or sign-in");
    }

    Employee find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE s.id = :id")
                .param("id", id)
                .query(Employee.class)
                .optional()
                .orElseThrow(() -> Hr.notFound("Employee"));
    }

    // -----------------------------------------------------------------------------
    // Certifications
    // -----------------------------------------------------------------------------

    List<Certification> certifications(UUID staffId) {
        return jdbc.sql(CERT_SQL + " WHERE c.staff_id = :staff ORDER BY c.expires_on NULLS LAST, c.name")
                .param("staff", staffId)
                .query(Certification.class)
                .list();
    }

    /** Certifications that have expired or expire within {@code days}, soonest first. */
    @GetMapping("/certifications/expiring")
    @PreAuthorize("hasAuthority('hr.read') or hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public List<Certification> expiring(@RequestParam UUID entityId, @RequestParam(defaultValue = "60") int days) {
        return jdbc.sql(CERT_SQL + """
                WHERE c.legal_entity_id = :entity AND s.is_active AND c.expires_on <= current_date + :days
                ORDER BY c.expires_on, s.name
                """)
                .param("entity", entityId)
                .param("days", Math.max(0, Math.min(days, 730)))
                .query(Certification.class)
                .list();
    }

    @PostMapping("/employees/{id}/certifications")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public List<Certification> addCertification(@PathVariable UUID id, @Valid @RequestBody CertificationRequest r) {
        Employee e = find(id);
        validate(r);
        jdbc.sql("""
                INSERT INTO staff_certifications (tenant_id, legal_entity_id, staff_id, name, issuer, number,
                    issued_on, expires_on, notes)
                VALUES (:tenant, :entity, :staff, :name, :issuer, :number, :issued, :expires, :notes)
                """)
                .param("tenant", TenantContext.require())
                .param("entity", e.legalEntityId())
                .param("staff", id)
                .params(certParams(r))
                .update();
        return certifications(id);
    }

    @PutMapping("/employees/{id}/certifications/{certId}")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public List<Certification> updateCertification(@PathVariable UUID id, @PathVariable UUID certId,
            @Valid @RequestBody CertificationRequest r) {
        validate(r);
        int n = jdbc.sql("""
                UPDATE staff_certifications SET name = :name, issuer = :issuer, number = :number,
                       issued_on = :issued, expires_on = :expires, notes = :notes
                WHERE id = :cert AND staff_id = :staff
                """)
                .param("cert", certId)
                .param("staff", id)
                .params(certParams(r))
                .update();
        if (n == 0) {
            throw Hr.notFound("Certification");
        }
        return certifications(id);
    }

    @DeleteMapping("/employees/{id}/certifications/{certId}")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public List<Certification> deleteCertification(@PathVariable UUID id, @PathVariable UUID certId) {
        jdbc.sql("DELETE FROM staff_certifications WHERE id = :cert AND staff_id = :staff")
                .param("cert", certId)
                .param("staff", id)
                .update();
        return certifications(id);
    }

    private static void validate(CertificationRequest r) {
        if (r.issuedOn() != null && r.expiresOn() != null && r.expiresOn().isBefore(r.issuedOn())) {
            throw Hr.unprocessable("The expiry date is before the issue date");
        }
    }

    private static Map<String, Object> certParams(CertificationRequest r) {
        var m = new java.util.HashMap<String, Object>();
        m.put("name", r.name().trim());
        m.put("issuer", Hr.blankToNull(r.issuer()));
        m.put("number", Hr.blankToNull(r.number()));
        m.put("issued", r.issuedOn());
        m.put("expires", r.expiresOn());
        m.put("notes", Hr.blankToNull(r.notes()));
        return m;
    }

    // -----------------------------------------------------------------------------
    // Self-service
    // -----------------------------------------------------------------------------

    public record Me(EmployeeDetail detail, boolean canApprove, boolean canManage) {
    }

    /** The signed-in user's own record, balances, leave and certifications. Needs no HR access. */
    @GetMapping("/me")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public Me me(@RequestParam UUID entityId, @RequestParam(required = false) Integer year) {
        UUID own = Hr.ownStaffId(jdbc, entityId);
        return new Me(own == null ? null : detail(find(own), year == null ? LocalDate.now().getYear() : year),
                Hr.has("leave.approve"), Hr.has("hr.manage"));
    }

    /** Active headcount by department, consultants left out. */
    public record Headcount(String department, int people) {
    }

    @GetMapping("/headcount")
    @PreAuthorize("hasAuthority('hr.read')")
    @Transactional(readOnly = true)
    public List<Headcount> headcount(@RequestParam UUID entityId) {
        return jdbc.sql("""
                SELECT coalesce(department, 'No department') AS department, count(*) AS people
                FROM staff WHERE legal_entity_id = :entity AND is_active AND employment_type <> 'CONSULTANT'
                GROUP BY 1 ORDER BY 2 DESC, 1
                """)
                .param("entity", entityId)
                .query(Headcount.class)
                .list();
    }
}
