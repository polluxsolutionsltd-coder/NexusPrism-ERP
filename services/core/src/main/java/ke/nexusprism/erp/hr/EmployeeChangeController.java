package ke.nexusprism.erp.hr;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.security.Permissions;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Changes to employee records asked for by people outside HR, such as a projects director
 * correcting a job title. The employee record is left alone until someone with HR rights
 * approves the request; only the fields the requester changed are then written, so edits HR
 * made in the meantime are kept.
 */
@RestController
@RequestMapping("/api/v1/hr")
public class EmployeeChangeController {

    /** The record's fields, in the order they are shown, with their labels. */
    static final Map<String, String> FIELDS = new LinkedHashMap<>();

    static {
        FIELDS.put("name", "Full name");
        FIELDS.put("jobTitle", "Job title");
        FIELDS.put("department", "Department");
        FIELDS.put("employmentType", "Employment");
        FIELDS.put("hireDate", "Start date");
        FIELDS.put("managerId", "Reports to");
        FIELDS.put("userId", "Sign-in");
        FIELDS.put("nationalId", "ID or passport number");
        FIELDS.put("kraPin", "KRA PIN");
        FIELDS.put("nssfNumber", "NSSF number");
        FIELDS.put("shifNumber", "SHA/SHIF number");
        FIELDS.put("dateOfBirth", "Date of birth");
        FIELDS.put("gender", "Gender");
        FIELDS.put("phone", "Phone");
        FIELDS.put("email", "Email");
        FIELDS.put("address", "Address");
        FIELDS.put("nextOfKin", "Next of kin");
        FIELDS.put("nextOfKinPhone", "Next of kin's phone");
        FIELDS.put("endDate", "Leaving date");
        FIELDS.put("endReason", "Reason for leaving");
    }

    private final JdbcClient jdbc;
    private final EmployeeController employees;
    private final AuditService audit;
    private final ObjectMapper json;

    public EmployeeChangeController(JdbcClient jdbc, EmployeeController employees, AuditService audit,
            ObjectMapper json) {
        this.jdbc = jdbc;
        this.employees = employees;
        this.audit = audit;
        this.json = json;
    }

    public record Change(String field, String label, String from, String to) {
    }

    public record ChangeRequest(UUID id, UUID staffId, String staffCode, String staffName, String reason,
            String status, UUID requestedBy, String requestedByName, OffsetDateTime requestedAt,
            String decidedByName, OffsetDateTime decidedAt, String decisionNote, List<Change> changes) {
    }

    public record NewRequest(@NotNull @Valid EmployeeController.EmployeeRequest changes, @NotBlank String reason) {
    }

    public record Decision(String note) {
    }

    /** Asks HR to change an employee record. Nothing changes until HR approves. */
    @PostMapping("/employees/{id}/change-requests")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('hr.request') or hasAuthority('hr.manage')")
    @Transactional
    public ChangeRequest request(@PathVariable UUID id, @Valid @RequestBody NewRequest body) {
        EmployeeController.Employee current = employees.find(id);
        EmployeeController.EmployeeRequest proposed = body.changes();
        if (!current.legalEntityId().equals(proposed.entityId())) {
            throw Hr.unprocessable("An employee cannot be moved to another company");
        }
        if (!current.code().equals(proposed.code().trim().toUpperCase())) {
            throw Hr.unprocessable("The staff number cannot be changed");
        }
        employees.validate(proposed, id);
        ObjectNode before = json.valueToTree(asRequest(current));
        ObjectNode after = json.valueToTree(proposed);
        if (diff(before, after).isEmpty()) {
            throw Hr.unprocessable("Nothing has changed on " + current.name() + "'s record");
        }
        UUID requestId = jdbc.sql("""
                INSERT INTO employee_change_requests (tenant_id, legal_entity_id, staff_id, proposed, previous,
                    reason, requested_by)
                VALUES (:tenant, :entity, :staff, CAST(:proposed AS jsonb), CAST(:previous AS jsonb), :reason, :user)
                RETURNING id
                """)
                .param("tenant", TenantContext.require())
                .param("entity", current.legalEntityId())
                .param("staff", id)
                .param("proposed", after.toString())
                .param("previous", before.toString())
                .param("reason", body.reason().trim())
                .param("user", AuthenticatedUser.userId())
                .query(UUID.class)
                .single();
        audit.record(AuthenticatedUser.userId(), "EMPLOYEE_CHANGE_REQUESTED", "staff", id,
                Map.of("request", requestId.toString(), "fields", diff(before, after).keySet()));
        return find(requestId);
    }

    /**
     * Change requests in a company, newest first. HR sees everyone's; others see only their own.
     * {@code status} narrows to one status; {@code staffId} to one employee.
     */
    @GetMapping("/change-requests")
    @PreAuthorize("hasAuthority('hr.request') or hasAuthority('hr.manage')")
    @Transactional(readOnly = true)
    public List<ChangeRequest> list(@RequestParam UUID entityId, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID staffId) {
        boolean hr = Hr.has(Permissions.HR_MANAGE);
        return jdbc.sql(SELECT_SQL + """
                WHERE r.legal_entity_id = :entity
                  AND (CAST(:status AS text) IS NULL OR r.status = :status)
                  AND (CAST(:staff AS uuid) IS NULL OR r.staff_id = :staff)
                  AND (:hr OR r.requested_by = :me)
                ORDER BY (r.status = 'PENDING') DESC, r.requested_at DESC
                LIMIT 200
                """)
                .param("entity", entityId)
                .param("status", status == null || status.isBlank() ? null : status.trim().toUpperCase())
                .param("staff", staffId)
                .param("hr", hr)
                .param("me", AuthenticatedUser.userId())
                .query((rs, n) -> row(rs))
                .list();
    }

    @PostMapping("/change-requests/{id}/approve")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public ChangeRequest approve(@PathVariable UUID id, @RequestBody(required = false) Decision d) {
        Stored s = pending(id);
        if (s.requestedBy().equals(AuthenticatedUser.userId())) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "You cannot approve your own change request. Someone else in HR needs to approve it");
        }
        EmployeeController.Employee current = employees.find(s.staffId());
        // Only the fields the requester changed are written, on top of the record as it is now.
        ObjectNode merged = json.valueToTree(asRequest(current));
        for (String field : diff(s.previous(), s.proposed()).keySet()) {
            merged.set(field, s.proposed().get(field));
        }
        employees.apply(current, json.treeToValue(merged, EmployeeController.EmployeeRequest.class));
        decide(id, "APPROVED", d == null ? null : d.note());
        audit.record(AuthenticatedUser.userId(), "EMPLOYEE_CHANGE_APPROVED", "staff", s.staffId(),
                Map.of("request", id.toString()));
        return find(id);
    }

    @PostMapping("/change-requests/{id}/reject")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public ChangeRequest reject(@PathVariable UUID id, @RequestBody(required = false) Decision d) {
        Stored s = pending(id);
        if (d == null || Hr.blankToNull(d.note()) == null) {
            throw Hr.unprocessable("Say why the change is rejected, so the person who asked knows");
        }
        decide(id, "REJECTED", d.note());
        audit.record(AuthenticatedUser.userId(), "EMPLOYEE_CHANGE_REJECTED", "staff", s.staffId(),
                Map.of("request", id.toString()));
        return find(id);
    }

    /** The person who asked can withdraw a request HR has not decided yet. */
    @PostMapping("/change-requests/{id}/cancel")
    @PreAuthorize("hasAuthority('hr.request') or hasAuthority('hr.manage')")
    @Transactional
    public ChangeRequest cancel(@PathVariable UUID id) {
        Stored s = pending(id);
        if (!s.requestedBy().equals(AuthenticatedUser.userId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only the person who asked for a change can withdraw it");
        }
        decide(id, "CANCELLED", null);
        return find(id);
    }

    // -----------------------------------------------------------------------------

    private static final String SELECT_SQL = """
            SELECT r.id, r.staff_id, s.code AS staff_code, s.name AS staff_name, r.reason, r.status,
                   r.requested_by, ru.full_name AS requested_by_name, r.requested_at,
                   du.full_name AS decided_by_name, r.decided_at, r.decision_note,
                   r.previous::text AS previous, r.proposed::text AS proposed
            FROM employee_change_requests r
            JOIN staff s ON s.id = r.staff_id
            LEFT JOIN users ru ON ru.id = r.requested_by
            LEFT JOIN users du ON du.id = r.decided_by
            """;

    private record Stored(UUID staffId, UUID requestedBy, String status, ObjectNode previous, ObjectNode proposed) {
    }

    private Stored pending(UUID id) {
        Stored s = jdbc.sql("""
                SELECT staff_id, requested_by, status, previous::text AS previous, proposed::text AS proposed
                FROM employee_change_requests WHERE id = :id FOR UPDATE
                """)
                .param("id", id)
                .query((rs, n) -> new Stored(rs.getObject("staff_id", UUID.class),
                        rs.getObject("requested_by", UUID.class), rs.getString("status"),
                        (ObjectNode) json.readTree(rs.getString("previous")),
                        (ObjectNode) json.readTree(rs.getString("proposed"))))
                .optional()
                .orElseThrow(() -> Hr.notFound("Change request"));
        if (!"PENDING".equals(s.status())) {
            throw Hr.unprocessable("This change request is already " + s.status().toLowerCase());
        }
        return s;
    }

    private void decide(UUID id, String status, String note) {
        jdbc.sql("""
                UPDATE employee_change_requests SET status = :status, decided_by = :user, decided_at = now(),
                       decision_note = :note
                WHERE id = :id
                """)
                .param("id", id)
                .param("status", status)
                .param("user", AuthenticatedUser.userId())
                .param("note", Hr.blankToNull(note))
                .update();
    }

    private ChangeRequest find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE r.id = :id").param("id", id).query((rs, n) -> row(rs)).single();
    }

    private ChangeRequest row(java.sql.ResultSet rs) throws java.sql.SQLException {
        JsonNode previous = json.readTree(rs.getString("previous"));
        JsonNode proposed = json.readTree(rs.getString("proposed"));
        List<Change> changes = new ArrayList<>();
        diff(previous, proposed).forEach((field, values) -> changes.add(
                new Change(field, FIELDS.get(field), shown(field, values[0]), shown(field, values[1]))));
        return new ChangeRequest(rs.getObject("id", UUID.class), rs.getObject("staff_id", UUID.class),
                rs.getString("staff_code"), rs.getString("staff_name"), rs.getString("reason"),
                rs.getString("status"), rs.getObject("requested_by", UUID.class), rs.getString("requested_by_name"),
                rs.getObject("requested_at", OffsetDateTime.class), rs.getString("decided_by_name"),
                rs.getObject("decided_at", OffsetDateTime.class), rs.getString("decision_note"), changes);
    }

    /** Fields whose value differs, as [from, to]. Blank and missing count as the same. */
    private static Map<String, String[]> diff(JsonNode before, JsonNode after) {
        Map<String, String[]> out = new LinkedHashMap<>();
        for (String field : FIELDS.keySet()) {
            String a = text(before.get(field));
            String b = text(after.get(field));
            if (field.equals("kraPin")) {
                a = a == null ? null : a.toUpperCase();
                b = b == null ? null : b.toUpperCase();
            }
            if (field.equals("employmentType") && b == null) {
                b = "PERMANENT";
            }
            if (!Objects.equals(a, b)) {
                out.put(field, new String[] {a, b});
            }
        }
        return out;
    }

    private static String text(JsonNode n) {
        if (n == null || n.isNull()) {
            return null;
        }
        String s = n.asString().trim();
        return s.isEmpty() ? null : s;
    }

    /** Shows people by name rather than by id. */
    private String shown(String field, String value) {
        if (value == null) {
            return null;
        }
        String sql = switch (field) {
            case "managerId" -> "SELECT name FROM staff WHERE id = CAST(:id AS uuid)";
            case "userId" -> "SELECT full_name FROM users WHERE id = CAST(:id AS uuid)";
            default -> null;
        };
        if (sql == null) {
            return value;
        }
        return jdbc.sql(sql).param("id", value).query(String.class).optional().orElse(value);
    }

    private static EmployeeController.EmployeeRequest asRequest(EmployeeController.Employee e) {
        return new EmployeeController.EmployeeRequest(e.legalEntityId(), e.code(), e.name(), e.jobTitle(),
                e.employmentType(), e.department(), e.nationalId(), e.kraPin(), e.nssfNumber(), e.shifNumber(),
                e.dateOfBirth(), e.gender(), e.phone(), e.email(), e.address(), e.nextOfKin(), e.nextOfKinPhone(),
                e.hireDate(), e.endDate(), e.endReason(), e.managerId(), e.userId());
    }
}
