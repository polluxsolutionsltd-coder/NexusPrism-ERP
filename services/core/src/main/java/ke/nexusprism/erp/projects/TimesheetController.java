package ke.nexusprism.erp.projects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Hours worked on projects. People with a sign-in record their own hours; project managers
 * can record anyone's. Approved hours are costed at the person's cost rate and count towards
 * the project's job cost.
 */
@RestController
@RequestMapping("/api/v1/projects/timesheets")
public class TimesheetController {

    private final JdbcClient jdbc;
    private final AuditService audit;

    public TimesheetController(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public record Entry(UUID id, UUID staffId, String staffCode, String staffName, UUID projectId,
            String projectNumber, String projectName, Long boqLineId, String boqDescription, UUID sprintId,
            String sprintName, LocalDate workDate,
            BigDecimal hours, String description, boolean billable, String status, BigDecimal costRate,
            BigDecimal chargeRate, BigDecimal cost, String decisionNote, String decidedByName,
            OffsetDateTime decidedAt, boolean invoiced) {
    }

    public record EntryInput(@NotNull UUID projectId, Long boqLineId, UUID sprintId, @NotNull LocalDate workDate,
            @NotNull BigDecimal hours, String description, Boolean billable) {
    }

    public record RecordRequest(@NotNull UUID entityId, UUID staffId, List<@Valid EntryInput> entries) {
    }

    public record DecisionRequest(List<UUID> ids, String note) {
    }

    private static final String SELECT_SQL = """
            SELECT t.id, t.staff_id, s.code AS staff_code, s.name AS staff_name, t.project_id,
                   p.number AS project_number, p.name AS project_name, t.boq_line_id, b.description AS boq_description,
                   t.sprint_id, sp.name AS sprint_name, t.work_date, t.hours, t.description, t.billable, t.status, t.cost_rate, t.charge_rate, t.cost,
                   t.decision_note, u.full_name AS decided_by_name, t.decided_at,
                   EXISTS (SELECT 1 FROM project_billings pb JOIN sales_invoices si ON si.id = pb.invoice_id
                           WHERE pb.id = t.billing_id AND si.status <> 'CANCELLED') AS invoiced
            FROM timesheet_entries t
            JOIN staff s ON s.id = t.staff_id
            JOIN projects p ON p.id = t.project_id
            LEFT JOIN project_boq_lines b ON b.id = t.boq_line_id
            LEFT JOIN project_sprints sp ON sp.id = t.sprint_id
            LEFT JOIN users u ON u.id = t.decided_by
            """;

    /**
     * Entries in a company. Someone who may only record time sees their own; project readers
     * see everyone's.
     */
    @GetMapping
    @PreAuthorize("hasAuthority('projects.read') or hasAuthority('timesheets.record')")
    @Transactional(readOnly = true)
    public List<Entry> list(@RequestParam UUID entityId, @RequestParam(required = false) UUID staffId,
            @RequestParam(required = false) UUID projectId, @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to, @RequestParam(required = false) String status) {
        UUID only = staffId;
        if (!Delivery.hasAuthority(Permissions.PROJECTS_READ)) {
            only = ownStaff(entityId).orElseThrow(() -> notLinked()).id();
        }
        return jdbc.sql(SELECT_SQL + """
                WHERE t.legal_entity_id = :entity
                  AND (CAST(:staff AS uuid) IS NULL OR t.staff_id = :staff)
                  AND (CAST(:project AS uuid) IS NULL OR t.project_id = :project)
                  AND (CAST(:from AS date) IS NULL OR t.work_date >= :from)
                  AND (CAST(:to AS date) IS NULL OR t.work_date <= :to)
                  AND (CAST(:status AS text) IS NULL OR t.status = :status)
                ORDER BY t.work_date DESC, s.name, p.number
                LIMIT 1000
                """)
                .param("entity", entityId)
                .param("staff", only)
                .param("project", projectId)
                .param("from", from)
                .param("to", to)
                .param("status", Delivery.blankToNull(status))
                .query(Entry.class)
                .list();
    }

    public record Me(StaffController.Staff staff, boolean canRecordForOthers) {
    }

    /** The staff record tied to the signed-in user in this company, if any. */
    @GetMapping("/me")
    @PreAuthorize("hasAuthority('projects.read') or hasAuthority('timesheets.record')")
    @Transactional(readOnly = true)
    public Me me(@RequestParam UUID entityId) {
        return new Me(ownStaff(entityId).orElse(null), Delivery.hasAuthority(Permissions.PROJECTS_MANAGE));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('timesheets.record') or hasAuthority('projects.manage')")
    @Transactional
    public List<Entry> record(@Valid @RequestBody RecordRequest r) {
        StaffController.Staff staff = staffFor(r.entityId(), r.staffId());
        if (!staff.isActive()) {
            throw Delivery.unprocessable(staff.name() + " is no longer active");
        }
        if (r.entries() == null || r.entries().isEmpty()) {
            throw Delivery.unprocessable("Enter some hours");
        }
        Map<LocalDate, BigDecimal> perDay = new HashMap<>();
        List<UUID> ids = new java.util.ArrayList<>();
        for (EntryInput e : r.entries()) {
            var project = Delivery.running(jdbc, e.projectId());
            if (!project.legalEntityId().equals(r.entityId())) {
                throw Delivery.unprocessable("Project " + project.number() + " belongs to another company");
            }
            BigDecimal hours = e.hours().setScale(2, RoundingMode.HALF_UP);
            if (hours.signum() <= 0 || hours.compareTo(BigDecimal.valueOf(24)) > 0) {
                throw Delivery.unprocessable("Hours must be more than 0 and at most 24 a day");
            }
            if (e.workDate().isAfter(LocalDate.now().plusDays(1))) {
                throw Delivery.unprocessable("Hours cannot be recorded for " + e.workDate() + " yet");
            }
            if (e.boqLineId() != null) {
                boolean onProject = jdbc.sql("SELECT count(*) FROM project_boq_lines WHERE id = :id AND project_id = :p")
                        .param("id", e.boqLineId()).param("p", project.id()).query(Integer.class).single() > 0;
                if (!onProject) {
                    throw Delivery.unprocessable("That BOQ line is not on project " + project.number());
                }
            }
            if (e.sprintId() != null) {
                boolean onProject = jdbc.sql("SELECT count(*) FROM project_sprints WHERE id = :id AND project_id = :p")
                        .param("id", e.sprintId()).param("p", project.id()).query(Integer.class).single() > 0;
                if (!onProject) {
                    throw Delivery.unprocessable("That sprint is not on project " + project.number());
                }
            }
            BigDecimal day = perDay.computeIfAbsent(e.workDate(), d -> jdbc.sql("""
                    SELECT coalesce(sum(hours), 0) FROM timesheet_entries
                    WHERE staff_id = :staff AND work_date = :date AND status <> 'REJECTED'
                    """).param("staff", staff.id()).param("date", d).query(BigDecimal.class).single());
            day = day.add(hours);
            if (day.compareTo(BigDecimal.valueOf(24)) > 0) {
                throw Delivery.unprocessable(staff.name() + " would have more than 24 hours on " + e.workDate());
            }
            perDay.put(e.workDate(), day);
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                    INSERT INTO timesheet_entries (id, tenant_id, legal_entity_id, staff_id, project_id, boq_line_id,
                        sprint_id, work_date, hours, description, billable, cost_rate, charge_rate, cost, created_by)
                    VALUES (:id, :tenant, :entity, :staff, :project, :boq, :sprint, :date, :hours, :description, :billable,
                        :costRate, :chargeRate, :cost, :user)
                    """)
                    .param("id", id)
                    .param("tenant", TenantContext.require())
                    .param("entity", r.entityId())
                    .param("staff", staff.id())
                    .param("project", project.id())
                    .param("boq", e.boqLineId())
                    .param("sprint", e.sprintId())
                    .param("date", e.workDate())
                    .param("hours", hours)
                    .param("description", Delivery.blankToNull(e.description()))
                    .param("billable", e.billable() == null || e.billable())
                    .param("costRate", staff.costRate())
                    .param("chargeRate", staff.chargeRate())
                    .param("cost", hours.multiply(staff.costRate()).setScale(2, RoundingMode.HALF_UP))
                    .param("user", AuthenticatedUser.userIdOrNull())
                    .update();
            ids.add(id);
        }
        return jdbc.sql(SELECT_SQL + " WHERE t.id IN (:ids) ORDER BY t.work_date, p.number")
                .param("ids", ids)
                .query(Entry.class)
                .list();
    }

    /** Removes hours not yet approved: one's own, or anyone's for a project manager. */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('timesheets.record') or hasAuthority('projects.manage')")
    @Transactional
    public void delete(@PathVariable UUID id) {
        var row = jdbc.sql("SELECT legal_entity_id, staff_id, status FROM timesheet_entries WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)})
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Entry not found"));
        if (row[2].equals("APPROVED")) {
            throw Delivery.unprocessable("Approved hours cannot be removed");
        }
        if (!Delivery.hasAuthority(Permissions.PROJECTS_MANAGE)
                && !ownStaff((UUID) row[0]).map(s -> s.id().equals(row[1])).orElse(false)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only remove your own hours");
        }
        jdbc.sql("DELETE FROM timesheet_entries WHERE id = :id").param("id", id).update();
    }

    @PostMapping("/approve")
    @PreAuthorize("hasAuthority('projects.approve')")
    @Transactional
    public Map<String, Integer> approve(@RequestBody DecisionRequest r) {
        return Map.of("approved", decide(r, "APPROVED"));
    }

    @PostMapping("/reject")
    @PreAuthorize("hasAuthority('projects.approve')")
    @Transactional
    public Map<String, Integer> reject(@RequestBody DecisionRequest r) {
        if (Delivery.blankToNull(r.note()) == null) {
            throw Delivery.unprocessable("Say why the hours are rejected");
        }
        return Map.of("rejected", decide(r, "REJECTED"));
    }

    private int decide(DecisionRequest r, String to) {
        if (r.ids() == null || r.ids().isEmpty()) {
            throw Delivery.unprocessable("Choose the hours to " + (to.equals("APPROVED") ? "approve" : "reject"));
        }
        int n = jdbc.sql("""
                UPDATE timesheet_entries SET status = :status, decision_note = :note, decided_by = :user,
                       decided_at = now()
                WHERE id IN (:ids) AND status = 'SUBMITTED'
                """)
                .param("status", to)
                .param("note", Delivery.blankToNull(r.note()))
                .param("user", AuthenticatedUser.userIdOrNull())
                .param("ids", r.ids())
                .update();
        audit.record(AuthenticatedUser.userId(), "TIMESHEETS_" + to, "timesheet_entries", null,
                Map.of("count", n));
        return n;
    }

    private StaffController.Staff staffFor(UUID entityId, UUID staffId) {
        if (Delivery.hasAuthority(Permissions.PROJECTS_MANAGE) && staffId != null) {
            var s = jdbc.sql(StaffController.SELECT_SQL + " WHERE s.id = :id")
                    .param("id", staffId)
                    .query(StaffController.Staff.class)
                    .optional()
                    .orElseThrow(() -> Delivery.unprocessable("Staff record not found"));
            if (!s.legalEntityId().equals(entityId)) {
                throw Delivery.unprocessable(s.name() + " is on another company's staff list");
            }
            return s;
        }
        var own = ownStaff(entityId).orElseThrow(this::notLinked);
        if (staffId != null && !staffId.equals(own.id())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only record your own hours");
        }
        return own;
    }

    private java.util.Optional<StaffController.Staff> ownStaff(UUID entityId) {
        UUID user = AuthenticatedUser.userIdOrNull();
        if (user == null) {
            return java.util.Optional.empty();
        }
        return jdbc.sql(StaffController.SELECT_SQL + " WHERE s.legal_entity_id = :entity AND s.user_id = :user")
                .param("entity", entityId)
                .param("user", user)
                .query(StaffController.Staff.class)
                .optional();
    }

    private ApiException notLinked() {
        return Delivery.unprocessable("Your sign-in is not on this company's staff list. Ask a project manager to add you.");
    }
}
