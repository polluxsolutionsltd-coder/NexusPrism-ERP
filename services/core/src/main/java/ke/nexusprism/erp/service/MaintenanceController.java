package ke.nexusprism.erp.service;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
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
 * Planned work on assets: preventive maintenance, calibration and Weights and Measures
 * verification, each repeating every so many months, and the visits that carry it out.
 */
@RestController
@RequestMapping("/api/v1/service/maintenance")
public class MaintenanceController {

    static final List<String> KINDS = List.of("PREVENTIVE", "CALIBRATION", "VERIFICATION");
    static final List<String> RESULTS = List.of("PASS", "FAIL", "ADJUSTED");

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final SequenceService sequences;
    private final AuditService audit;

    public MaintenanceController(JdbcClient jdbc, LegalEntityRepository entities, SequenceService sequences,
            AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.sequences = sequences;
        this.audit = audit;
    }

    public record Plan(UUID id, UUID legalEntityId, UUID assetId, String assetNumber, String assetName,
            UUID customerId, String customerName, String site, UUID contractId, String contractNumber, String kind,
            String title, int intervalMonths, LocalDate nextDue, LocalDate lastDone, String checklist,
            boolean isActive, boolean overdue, UUID openVisitId, String openVisitNumber, LocalDate openVisitDate) {
    }

    public record Visit(UUID id, UUID legalEntityId, String number, UUID planId, UUID assetId, String assetNumber,
            String assetName, String customerName, String site, String location, UUID contractId,
            String contractNumber, String kind, String title, LocalDate scheduledFor, UUID assignedTo,
            String assignedToName, String status, String checklist, LocalDate doneOn, String result, String findings,
            String certificateRef, BigDecimal hours, String completedByName, boolean overdue) {
    }

    public record PlanRequest(@NotNull UUID entityId, @NotNull UUID assetId, UUID contractId, String kind,
            @NotBlank String title, @NotNull Integer intervalMonths, @NotNull LocalDate nextDue, String checklist,
            Boolean isActive) {
    }

    public record FromContractRequest(@NotNull UUID contractId, LocalDate firstDue, String checklist) {
    }

    public record FromContractResult(int added, int alreadyPlanned, List<Plan> plans) {
    }

    public record ScheduleRequest(LocalDate scheduledFor, UUID assignedTo) {
    }

    public record ScheduleDueRequest(@NotNull UUID entityId, Integer withinDays, UUID assignedTo) {
    }

    public record VisitRequest(@NotNull UUID entityId, @NotNull UUID assetId, String kind, @NotBlank String title,
            @NotNull LocalDate scheduledFor, UUID assignedTo, String checklist) {
    }

    public record CompleteRequest(LocalDate doneOn, @NotBlank String result, String findings, String certificateRef,
            BigDecimal hours, String checklist) {
    }

    public record Count(String key, int count) {
    }

    public record Summary(List<Count> overdueByKind, int dueNext30Days, int visitsScheduled, int visitsOverdue,
            int failedLast90Days) {
    }

    private static final String PLAN_SQL = """
            SELECT p.id, p.legal_entity_id, p.asset_id, a.number AS asset_number, a.name AS asset_name, a.customer_id,
                   cu.name AS customer_name, a.site, p.contract_id, c.number AS contract_number, p.kind, p.title,
                   p.interval_months, p.next_due, p.last_done, p.checklist, p.is_active,
                   (p.is_active AND p.next_due < current_date) AS overdue,
                   v.id AS open_visit_id, v.number AS open_visit_number, v.scheduled_for AS open_visit_date
            FROM maintenance_plans p
            JOIN service_assets a ON a.id = p.asset_id
            JOIN customers cu ON cu.id = a.customer_id
            LEFT JOIN service_contracts c ON c.id = p.contract_id
            LEFT JOIN maintenance_visits v ON v.plan_id = p.id AND v.status = 'SCHEDULED'
            """;

    static final String VISIT_SQL = """
            SELECT v.id, v.legal_entity_id, v.number, v.plan_id, v.asset_id, a.number AS asset_number,
                   a.name AS asset_name, cu.name AS customer_name, a.site, a.location, v.contract_id,
                   c.number AS contract_number, v.kind, v.title, v.scheduled_for, v.assigned_to,
                   s.name AS assigned_to_name, v.status, v.checklist, v.done_on, v.result, v.findings,
                   v.certificate_ref, v.hours, u.full_name AS completed_by_name,
                   (v.status = 'SCHEDULED' AND v.scheduled_for < current_date) AS overdue
            FROM maintenance_visits v
            JOIN service_assets a ON a.id = v.asset_id
            JOIN customers cu ON cu.id = a.customer_id
            LEFT JOIN service_contracts c ON c.id = v.contract_id
            LEFT JOIN staff s ON s.id = v.assigned_to
            LEFT JOIN users u ON u.id = v.completed_by
            """;

    // ---- plans -----------------------------------------------------------------------------

    /** Plans, soonest due first. {@code withinDays} keeps active plans due by then. */
    @GetMapping("/plans")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<Plan> plans(@RequestParam UUID entityId, @RequestParam(required = false) UUID assetId,
            @RequestParam(required = false) UUID contractId, @RequestParam(required = false) String kind,
            @RequestParam(required = false) Integer withinDays, @RequestParam(required = false) Boolean includeInactive) {
        entities.require(entityId);
        return jdbc.sql(PLAN_SQL + """
                WHERE p.legal_entity_id = :entity
                  AND (CAST(:asset AS uuid) IS NULL OR p.asset_id = :asset)
                  AND (CAST(:contract AS uuid) IS NULL OR p.contract_id = :contract)
                  AND (CAST(:kind AS text) IS NULL OR p.kind = :kind)
                  AND (:all OR p.is_active)
                  AND (CAST(:within AS integer) IS NULL OR (p.is_active AND p.next_due <= current_date + CAST(:within AS integer)))
                ORDER BY p.is_active DESC, p.next_due, a.number
                LIMIT 2000
                """)
                .param("entity", entityId)
                .param("asset", assetId)
                .param("contract", contractId)
                .param("kind", Svc.blankToNull(kind))
                .param("all", Boolean.TRUE.equals(includeInactive) || assetId != null)
                .param("within", withinDays)
                .query(Plan.class)
                .list();
    }

    Plan plan(UUID id) {
        return jdbc.sql(PLAN_SQL + " WHERE p.id = :id").param("id", id).query(Plan.class).optional()
                .orElseThrow(() -> Svc.notFound("Maintenance plan"));
    }

    @PostMapping("/plans")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public Plan createPlan(@Valid @RequestBody PlanRequest r) {
        entities.require(r.entityId());
        validatePlan(r);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO maintenance_plans (id, tenant_id, legal_entity_id, asset_id, contract_id, kind, title,
                    interval_months, next_due, checklist)
                VALUES (:id, :tenant, :entity, :asset, :contract, :kind, :title, :interval, :due, :checklist)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", r.entityId())
                .param("asset", r.assetId())
                .param("contract", r.contractId())
                .param("kind", kind(r.kind()))
                .param("title", r.title().trim())
                .param("interval", r.intervalMonths())
                .param("due", r.nextDue())
                .param("checklist", Svc.blankToNull(r.checklist()))
                .update();
        return plan(id);
    }

    @PutMapping("/plans/{id}")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public Plan updatePlan(@PathVariable UUID id, @Valid @RequestBody PlanRequest r) {
        Plan p = plan(id);
        if (!p.assetId().equals(r.assetId()) || !p.legalEntityId().equals(r.entityId())) {
            throw Svc.unprocessable("A plan stays on its asset. Make a new plan for another asset");
        }
        validatePlan(r);
        jdbc.sql("""
                UPDATE maintenance_plans SET contract_id = :contract, kind = :kind, title = :title,
                       interval_months = :interval, next_due = :due, checklist = :checklist, is_active = :active
                WHERE id = :id
                """)
                .param("contract", r.contractId())
                .param("kind", kind(r.kind()))
                .param("title", r.title().trim())
                .param("interval", r.intervalMonths())
                .param("due", r.nextDue())
                .param("checklist", Svc.blankToNull(r.checklist()))
                .param("active", r.isActive() == null || r.isActive())
                .param("id", id)
                .update();
        return plan(id);
    }

    @DeleteMapping("/plans/{id}")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public void deletePlan(@PathVariable UUID id) {
        plan(id);
        int visits = jdbc.sql("SELECT count(*) FROM maintenance_visits WHERE plan_id = :id").param("id", id)
                .query(Integer.class).single();
        if (visits > 0) {
            throw Svc.unprocessable("This plan has visits. Switch it off instead");
        }
        jdbc.sql("DELETE FROM maintenance_plans WHERE id = :id").param("id", id).update();
    }

    /**
     * Gives every asset on a contract a preventive maintenance plan at the contract's visits a
     * year (four visits: every three months). Assets that already have an active preventive
     * plan on the contract are skipped.
     */
    @PostMapping("/plans/from-contract")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public FromContractResult fromContract(@Valid @RequestBody FromContractRequest r) {
        var c = jdbc.sql("""
                SELECT legal_entity_id, number, title, start_date, pm_visits_per_year, status
                FROM service_contracts WHERE id = :id
                """)
                .param("id", r.contractId())
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, LocalDate.class), rs.getInt(5), rs.getString(6)})
                .optional()
                .orElseThrow(() -> Svc.notFound("Service contract"));
        int visits = (int) c[4];
        if (visits == 0) {
            throw Svc.unprocessable(c[1] + " includes no maintenance visits. Set the visits a year on the contract");
        }
        if (c[5].equals("CANCELLED")) {
            throw Svc.unprocessable(c[1] + " has been cancelled");
        }
        int interval = Math.max(1, 12 / visits);
        LocalDate start = (LocalDate) c[3];
        LocalDate first = r.firstDue() != null ? r.firstDue() : start.plusMonths(interval);
        List<UUID> assets = jdbc.sql("""
                SELECT ca.asset_id FROM service_contract_assets ca JOIN service_assets a ON a.id = ca.asset_id
                WHERE ca.contract_id = :id AND a.status <> 'RETIRED' ORDER BY a.number
                """)
                .param("id", r.contractId())
                .query(UUID.class)
                .list();
        if (assets.isEmpty()) {
            throw Svc.unprocessable(c[1] + " covers no assets yet");
        }
        int added = 0;
        int already = 0;
        List<UUID> ids = new ArrayList<>();
        for (UUID asset : assets) {
            boolean planned = jdbc.sql("""
                    SELECT count(*) > 0 FROM maintenance_plans
                    WHERE asset_id = :asset AND contract_id = :contract AND kind = 'PREVENTIVE' AND is_active
                    """)
                    .param("asset", asset)
                    .param("contract", r.contractId())
                    .query(Boolean.class)
                    .single();
            if (planned) {
                already++;
                continue;
            }
            ids.add(createPlan(new PlanRequest((UUID) c[0], asset, r.contractId(), "PREVENTIVE",
                    "Preventive maintenance (" + c[1] + ")", interval, first, r.checklist(), true)).id());
            added++;
        }
        List<Plan> plans = ids.isEmpty() ? List.of()
                : jdbc.sql(PLAN_SQL + " WHERE p.id IN (:ids) ORDER BY a.number").param("ids", ids).query(Plan.class)
                        .list();
        return new FromContractResult(added, already, plans);
    }

    // ---- visits ----------------------------------------------------------------------------

    @GetMapping("/visits")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<Visit> visits(@RequestParam UUID entityId, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID assetId, @RequestParam(required = false) UUID assignedTo,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        entities.require(entityId);
        return jdbc.sql(VISIT_SQL + """
                WHERE v.legal_entity_id = :entity
                  AND (CAST(:status AS text) IS NULL OR v.status = :status)
                  AND (CAST(:asset AS uuid) IS NULL OR v.asset_id = :asset)
                  AND (CAST(:assignee AS uuid) IS NULL OR v.assigned_to = :assignee)
                  AND (CAST(:from AS date) IS NULL OR coalesce(v.done_on, v.scheduled_for) >= :from)
                  AND (CAST(:to AS date) IS NULL OR coalesce(v.done_on, v.scheduled_for) <= :to)
                ORDER BY CASE v.status WHEN 'SCHEDULED' THEN 0 ELSE 1 END,
                         CASE WHEN v.status = 'SCHEDULED' THEN v.scheduled_for END,
                         coalesce(v.done_on, v.scheduled_for) DESC, v.number DESC
                LIMIT 2000
                """)
                .param("entity", entityId)
                .param("status", Svc.blankToNull(status))
                .param("asset", assetId)
                .param("assignee", assignedTo)
                .param("from", from)
                .param("to", to)
                .query(Visit.class)
                .list();
    }

    public Visit visit(UUID id) {
        return jdbc.sql(VISIT_SQL + " WHERE v.id = :id").param("id", id).query(Visit.class).optional()
                .orElseThrow(() -> Svc.notFound("Visit"));
    }

    @GetMapping("/visits/{id}")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public Visit getVisit(@PathVariable UUID id) {
        return visit(id);
    }

    /** A one-off visit not tied to a plan, such as a site survey or an extra check. */
    @PostMapping("/visits")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public Visit createVisit(@Valid @RequestBody VisitRequest r) {
        entities.require(r.entityId());
        requireAsset(r.entityId(), r.assetId());
        if (r.assignedTo() != null) {
            requireStaff(r.entityId(), r.assignedTo());
        }
        return insertVisit(r.entityId(), null, r.assetId(), liveContract(r.assetId()), kind(r.kind()), r.title().trim(),
                r.scheduledFor(), r.assignedTo(), r.checklist());
    }

    /** Books the plan's next visit, on its due date unless another is given. */
    @PostMapping("/plans/{id}/schedule")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public Visit schedule(@PathVariable UUID id, @RequestBody(required = false) ScheduleRequest r) {
        Plan p = lockPlan(id);
        if (!p.isActive()) {
            throw Svc.unprocessable("This plan is switched off");
        }
        if (p.openVisitId() != null) {
            throw Svc.unprocessable("Visit " + p.openVisitNumber() + " is already booked for this plan");
        }
        UUID assignee = r == null ? null : r.assignedTo();
        if (assignee != null) {
            requireStaff(p.legalEntityId(), assignee);
        }
        LocalDate date = r == null || r.scheduledFor() == null ? p.nextDue() : r.scheduledFor();
        return insertVisit(p.legalEntityId(), id, p.assetId(),
                p.contractId() != null ? p.contractId() : liveContract(p.assetId()), p.kind(), p.title(), date,
                assignee, p.checklist());
    }

    /** Books a visit for every active plan due within the days given (30 by default) without one. */
    @PostMapping("/schedule-due")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public List<Visit> scheduleDue(@Valid @RequestBody ScheduleDueRequest r) {
        int within = r.withinDays() == null ? 30 : r.withinDays();
        List<Visit> booked = new ArrayList<>();
        for (Plan p : plans(r.entityId(), null, null, null, within, false)) {
            if (p.openVisitId() == null) {
                booked.add(schedule(p.id(), new ScheduleRequest(null, r.assignedTo())));
            }
        }
        return booked;
    }

    @PutMapping("/visits/{id}")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public Visit updateVisit(@PathVariable UUID id, @Valid @RequestBody VisitRequest r) {
        Visit v = requireScheduled(id);
        if (r.assignedTo() != null) {
            requireStaff(v.legalEntityId(), r.assignedTo());
        }
        jdbc.sql("""
                UPDATE maintenance_visits SET title = :title, scheduled_for = :date, assigned_to = :assignee,
                       checklist = :checklist
                WHERE id = :id
                """)
                .param("title", r.title().trim())
                .param("date", r.scheduledFor())
                .param("assignee", r.assignedTo())
                .param("checklist", Svc.blankToNull(r.checklist()))
                .param("id", id)
                .update();
        return visit(id);
    }

    /**
     * Records the work done. The plan's next due date moves on from the day the work was done,
     * so a late visit does not leave the next one overdue.
     */
    @PostMapping("/visits/{id}/complete")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public Visit complete(@PathVariable UUID id, @Valid @RequestBody CompleteRequest r) {
        return completeVisit(id, r);
    }

    /** Records a scheduled visit as done and moves its plan on. Callers check access. */
    public Visit completeVisit(UUID id, CompleteRequest r) {
        Visit v = requireScheduled(id);
        if (!RESULTS.contains(r.result())) {
            throw Svc.unprocessable("Choose pass, fail or adjusted");
        }
        LocalDate done = r.doneOn() == null ? LocalDate.now() : r.doneOn();
        if (done.isAfter(LocalDate.now())) {
            throw Svc.unprocessable("The work cannot be done in the future");
        }
        if (r.hours() != null && r.hours().signum() <= 0) {
            throw Svc.unprocessable("Hours must be more than 0");
        }
        if (!v.kind().equals("PREVENTIVE") && !r.result().equals("FAIL") && Svc.blankToNull(r.certificateRef()) == null) {
            throw Svc.unprocessable("Give the certificate or sticker number for the "
                    + (v.kind().equals("CALIBRATION") ? "calibration" : "verification"));
        }
        jdbc.sql("""
                UPDATE maintenance_visits SET status = 'DONE', done_on = :done, result = :result, findings = :findings,
                       certificate_ref = :cert, hours = :hours, checklist = coalesce(:checklist, checklist),
                       completed_by = :user
                WHERE id = :id
                """)
                .param("done", done)
                .param("result", r.result())
                .param("findings", Svc.blankToNull(r.findings()))
                .param("cert", Svc.blankToNull(r.certificateRef()))
                .param("hours", r.hours())
                .param("checklist", Svc.blankToNull(r.checklist()))
                .param("user", AuthenticatedUser.userIdOrNull())
                .param("id", id)
                .update();
        if (v.planId() != null) {
            jdbc.sql("""
                    UPDATE maintenance_plans SET last_done = :done,
                           next_due = (CAST(:done AS date) + make_interval(months => interval_months))::date
                    WHERE id = :plan
                    """)
                    .param("done", done)
                    .param("plan", v.planId())
                    .update();
        }
        audit.record(AuthenticatedUser.userId(), "MAINTENANCE_DONE", "maintenance_visit", id,
                Map.of("number", v.number(), "result", r.result()));
        return visit(id);
    }

    @PostMapping("/visits/{id}/cancel")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public Visit cancel(@PathVariable UUID id) {
        requireScheduled(id);
        jdbc.sql("UPDATE maintenance_visits SET status = 'CANCELLED' WHERE id = :id").param("id", id).update();
        return visit(id);
    }

    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public Summary summary(@RequestParam UUID entityId) {
        entities.require(entityId);
        List<Count> overdue = KINDS.stream().map(k -> new Count(k, jdbc.sql("""
                SELECT count(*) FROM maintenance_plans
                WHERE legal_entity_id = :e AND is_active AND kind = :k AND next_due < current_date
                """).param("e", entityId).param("k", k).query(Integer.class).single())).toList();
        int dueSoon = jdbc.sql("""
                SELECT count(*) FROM maintenance_plans
                WHERE legal_entity_id = :e AND is_active AND next_due BETWEEN current_date AND current_date + 30
                """).param("e", entityId).query(Integer.class).single();
        var visits = jdbc.sql("""
                SELECT count(*) FILTER (WHERE status = 'SCHEDULED') AS scheduled,
                       count(*) FILTER (WHERE status = 'SCHEDULED' AND scheduled_for < current_date) AS late,
                       count(*) FILTER (WHERE status = 'DONE' AND result = 'FAIL'
                                        AND done_on >= current_date - 90) AS failed
                FROM maintenance_visits WHERE legal_entity_id = :e
                """).param("e", entityId)
                .query((rs, n) -> new int[] {rs.getInt(1), rs.getInt(2), rs.getInt(3)}).single();
        return new Summary(overdue, dueSoon, visits[0], visits[1], visits[2]);
    }

    // ---- helpers ---------------------------------------------------------------------------

    private Visit insertVisit(UUID entityId, UUID planId, UUID assetId, UUID contractId, String kind, String title,
            LocalDate date, UUID assignee, String checklist) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO maintenance_visits (id, tenant_id, legal_entity_id, number, plan_id, asset_id, contract_id,
                    kind, title, scheduled_for, assigned_to, checklist, created_by)
                VALUES (:id, :tenant, :entity, :number, :plan, :asset, :contract, :kind, :title, :date, :assignee,
                    :checklist, :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", entityId)
                .param("number", sequences.next(entityId, "MV"))
                .param("plan", planId)
                .param("asset", assetId)
                .param("contract", contractId)
                .param("kind", kind)
                .param("title", title)
                .param("date", date)
                .param("assignee", assignee)
                .param("checklist", Svc.blankToNull(checklist))
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
        return visit(id);
    }

    private UUID liveContract(UUID assetId) {
        return jdbc.sql("""
                SELECT c.id FROM service_contract_assets ca JOIN service_contracts c ON c.id = ca.contract_id
                WHERE ca.asset_id = :asset AND\s""" + AssetController.LIVE_CONTRACT + """
                ORDER BY c.start_date DESC LIMIT 1
                """)
                .param("asset", assetId)
                .query(UUID.class)
                .optional()
                .orElse(null);
    }

    private void validatePlan(PlanRequest r) {
        requireAsset(r.entityId(), r.assetId());
        if (r.kind() != null && !KINDS.contains(r.kind())) {
            throw Svc.unprocessable("Choose preventive maintenance, calibration or verification");
        }
        if (r.intervalMonths() < 1 || r.intervalMonths() > 120) {
            throw Svc.unprocessable("The interval must be between 1 and 120 months");
        }
        if (r.contractId() != null) {
            boolean ok = jdbc.sql("""
                    SELECT count(*) > 0 FROM service_contract_assets WHERE contract_id = :c AND asset_id = :a
                    """).param("c", r.contractId()).param("a", r.assetId()).query(Boolean.class).single();
            if (!ok) {
                throw Svc.unprocessable("That contract does not cover this asset");
            }
        }
    }

    private void requireAsset(UUID entityId, UUID assetId) {
        String status = jdbc.sql("SELECT status FROM service_assets WHERE id = :id AND legal_entity_id = :e")
                .param("id", assetId).param("e", entityId).query(String.class).optional()
                .orElseThrow(() -> Svc.unprocessable("That asset is not in this company"));
        if (status.equals("RETIRED")) {
            throw Svc.unprocessable("That asset has been retired");
        }
    }

    private void requireStaff(UUID entityId, UUID staffId) {
        boolean ok = jdbc.sql("SELECT count(*) > 0 FROM staff WHERE id = :id AND legal_entity_id = :e AND is_active")
                .param("id", staffId).param("e", entityId).query(Boolean.class).single();
        if (!ok) {
            throw Svc.unprocessable("Choose an active member of staff in this company");
        }
    }

    private Plan lockPlan(UUID id) {
        jdbc.sql("SELECT id FROM maintenance_plans WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class)
                .optional().orElseThrow(() -> Svc.notFound("Maintenance plan"));
        return plan(id);
    }

    private Visit requireScheduled(UUID id) {
        jdbc.sql("SELECT id FROM maintenance_visits WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class)
                .optional().orElseThrow(() -> Svc.notFound("Visit"));
        Visit v = visit(id);
        if (!v.status().equals("SCHEDULED")) {
            throw Svc.unprocessable(v.number() + " is " + v.status().toLowerCase());
        }
        return v;
    }

    private static String kind(String k) {
        return k == null ? "PREVENTIVE" : k;
    }
}
