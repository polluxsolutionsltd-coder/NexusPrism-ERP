package ke.nexusprism.erp.projects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.documents.DocumentMath;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.sales.SalesInvoiceService;
import ke.nexusprism.erp.security.AuthenticatedUser;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Billing a project: milestones, retainers and time. Each "invoice" action makes a draft sales
 * invoice on the project, in the company's base currency, for sales to check and post.
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/billing")
public class ProjectBillingController {

    /** A billing counts unless its invoice was a draft that has since been cancelled. */
    static final String LIVE_BILLING = """
            EXISTS (SELECT 1 FROM sales_invoices si WHERE si.id = pb.invoice_id AND si.status <> 'CANCELLED')""";

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final SalesInvoiceService invoices;
    private final AuditService audit;

    public ProjectBillingController(JdbcClient jdbc, LegalEntityRepository entities, SalesInvoiceService invoices,
            AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.invoices = invoices;
        this.audit = audit;
    }

    // ---- views -------------------------------------------------------------------------------

    public record Milestone(UUID id, int seq, String name, String description, LocalDate dueDate, BigDecimal amount,
            String taxCode, String status, LocalDate acceptedOn, String acceptanceNote, UUID invoiceId,
            String invoiceNumber, String invoiceStatus) {
    }

    public record Retainer(UUID id, String description, BigDecimal amount, String taxCode, String frequency,
            LocalDate startDate, LocalDate endDate, BigDecimal includedHours, boolean isActive,
            LocalDate nextPeriodStart, LocalDate nextPeriodEnd, BigDecimal invoicedToDate) {
    }

    public record UnbilledTime(UUID staffId, String staffName, BigDecimal chargeRate, BigDecimal hours,
            BigDecimal amount, LocalDate firstDate, LocalDate lastDate, int entries) {
    }

    public record Billing(UUID id, String kind, UUID invoiceId, String invoiceNumber, String invoiceStatus,
            LocalDate invoiceDate, String label, LocalDate periodStart, LocalDate periodEnd, BigDecimal amount) {
    }

    public record Summary(BigDecimal contractValue, BigDecimal milestonesTotal, BigDecimal billed,
            List<Milestone> milestones, List<Retainer> retainers, List<UnbilledTime> unbilledTime,
            List<Billing> billings, boolean canBill, String cannotBillReason) {
    }

    @GetMapping
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public Summary get(@PathVariable UUID projectId, @RequestParam(required = false) LocalDate timeTo) {
        var project = Delivery.project(jdbc, projectId);
        List<Milestone> milestones = milestones(projectId);
        List<Retainer> retainers = jdbc.sql("""
                SELECT r.id, r.description, r.amount, r.tax_code, r.frequency, r.start_date, r.end_date,
                       r.included_hours, r.is_active,
                       coalesce((SELECT sum(pb.amount) FROM project_billings pb WHERE pb.retainer_id = r.id
                                 AND %s), 0) AS invoiced
                FROM project_retainers r WHERE r.project_id = :id ORDER BY r.start_date, r.description
                """.formatted(LIVE_BILLING))
                .param("id", projectId)
                .query((rs, n) -> {
                    var id = rs.getObject("id", UUID.class);
                    var freq = rs.getString("frequency");
                    var start = rs.getObject("start_date", LocalDate.class);
                    var end = rs.getObject("end_date", LocalDate.class);
                    return new Object[] {id, rs.getString("description"), rs.getBigDecimal("amount"),
                            rs.getString("tax_code"), freq, start, end, rs.getBigDecimal("included_hours"),
                            rs.getBoolean("is_active"), rs.getBigDecimal("invoiced")};
                })
                .list()
                .stream()
                .map(o -> {
                    LocalDate[] next = nextPeriod((UUID) o[0], (String) o[4], (LocalDate) o[5], (LocalDate) o[6]);
                    return new Retainer((UUID) o[0], (String) o[1], (BigDecimal) o[2], (String) o[3], (String) o[4],
                            (LocalDate) o[5], (LocalDate) o[6], (BigDecimal) o[7], (Boolean) o[8],
                            next == null ? null : next[0], next == null ? null : next[1], (BigDecimal) o[9]);
                })
                .toList();
        List<UnbilledTime> time = unbilledTime(projectId, timeTo);
        List<Billing> billings = jdbc.sql("""
                SELECT pb.id, pb.kind, pb.invoice_id, si.number AS invoice_number, si.status AS invoice_status,
                       si.invoice_date,
                       coalesce(m.name, r.description, 'Time and materials') AS label,
                       pb.period_start, pb.period_end, pb.amount
                FROM project_billings pb
                JOIN sales_invoices si ON si.id = pb.invoice_id
                LEFT JOIN project_milestones m ON m.id = pb.milestone_id
                LEFT JOIN project_retainers r ON r.id = pb.retainer_id
                WHERE pb.project_id = :id
                ORDER BY pb.created_at DESC
                """)
                .param("id", projectId)
                .query(Billing.class)
                .list();
        BigDecimal contract = jdbc.sql("SELECT contract_value FROM projects WHERE id = :id").param("id", projectId)
                .query(BigDecimal.class).optional().orElse(null);
        BigDecimal milestonesTotal = milestones.stream().map(Milestone::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal billed = billings.stream().filter(b -> !b.invoiceStatus().equals("CANCELLED"))
                .map(Billing::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        String reason = cannotBill(projectId);
        return new Summary(contract, milestonesTotal, billed, milestones, retainers, time, billings, reason == null,
                reason);
    }

    private List<Milestone> milestones(UUID projectId) {
        return jdbc.sql("""
                SELECT m.id, m.seq, m.name, m.description, m.due_date, m.amount, m.tax_code, m.status, m.accepted_on,
                       m.acceptance_note, b.invoice_id, b.invoice_number, b.invoice_status
                FROM project_milestones m
                LEFT JOIN LATERAL (
                    SELECT pb.invoice_id, si.number AS invoice_number, si.status AS invoice_status
                    FROM project_billings pb JOIN sales_invoices si ON si.id = pb.invoice_id
                    WHERE pb.milestone_id = m.id AND si.status <> 'CANCELLED'
                    ORDER BY pb.created_at DESC LIMIT 1) b ON true
                WHERE m.project_id = :id ORDER BY m.seq
                """)
                .param("id", projectId)
                .query(Milestone.class)
                .list();
    }

    private List<UnbilledTime> unbilledTime(UUID projectId, LocalDate to) {
        return jdbc.sql("""
                SELECT t.staff_id, s.name AS staff_name, t.charge_rate, sum(t.hours) AS hours,
                       sum(round(t.hours * coalesce(t.charge_rate, 0), 2)) AS amount,
                       min(t.work_date) AS first_date, max(t.work_date) AS last_date, count(*) AS entries
                FROM timesheet_entries t JOIN staff s ON s.id = t.staff_id
                WHERE t.project_id = :id AND t.status = 'APPROVED' AND t.billable
                  AND (CAST(:to AS date) IS NULL OR t.work_date <= :to)
                  AND (t.billing_id IS NULL OR NOT EXISTS (
                        SELECT 1 FROM project_billings pb JOIN sales_invoices si ON si.id = pb.invoice_id
                        WHERE pb.id = t.billing_id AND si.status <> 'CANCELLED'))
                GROUP BY t.staff_id, s.name, t.charge_rate
                ORDER BY s.name
                """)
                .param("id", projectId)
                .param("to", to)
                .query(UnbilledTime.class)
                .list();
    }

    /** Why invoices cannot be raised for the project, or null when they can. */
    private String cannotBill(UUID projectId) {
        var row = jdbc.sql("SELECT customer_id, status FROM projects WHERE id = :id").param("id", projectId)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)}).single();
        if (row[0] == null) {
            return "This is a company project with no customer to invoice";
        }
        if (row[1].equals("STOPPED")) {
            return "The project has been stopped";
        }
        return null;
    }

    /** The next period a retainer has not yet been invoiced for, or null when it has ended. */
    private LocalDate[] nextPeriod(UUID retainerId, String frequency, LocalDate start, LocalDate end) {
        LocalDate last = jdbc.sql("SELECT max(pb.period_end) FROM project_billings pb WHERE pb.retainer_id = :id AND "
                + LIVE_BILLING)
                .param("id", retainerId)
                .query(LocalDate.class)
                .optional()
                .orElse(null);
        LocalDate from = last == null ? start : last.plusDays(1);
        if (end != null && from.isAfter(end)) {
            return null;
        }
        int months = switch (frequency) {
            case "QUARTERLY" -> 3;
            case "ANNUALLY" -> 12;
            default -> 1;
        };
        LocalDate to = from.plusMonths(months).minusDays(1);
        if (end != null && to.isAfter(end)) {
            to = end;
        }
        return new LocalDate[] {from, to};
    }

    // ---- milestones ----------------------------------------------------------------------

    public record MilestoneRequest(@NotBlank String name, String description, LocalDate dueDate,
            @NotNull BigDecimal amount, String taxCode, Integer seq) {
    }

    public record Acceptance(LocalDate acceptedOn, String note) {
    }

    public record InvoiceRequest(LocalDate invoiceDate, LocalDate timeTo) {
    }

    @PostMapping("/milestones")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Milestone> addMilestone(@PathVariable UUID projectId, @Valid @RequestBody MilestoneRequest r) {
        var project = Delivery.project(jdbc, projectId);
        validate(r.amount(), r.taxCode());
        int seq = r.seq() != null ? r.seq() : jdbc.sql("SELECT coalesce(max(seq), 0) + 1 FROM project_milestones WHERE project_id = :id")
                .param("id", projectId).query(Integer.class).single();
        jdbc.sql("""
                INSERT INTO project_milestones (tenant_id, legal_entity_id, project_id, seq, name, description, due_date,
                    amount, tax_code)
                VALUES (:tenant, :entity, :project, :seq, :name, :description, :due, :amount, :tax)
                """)
                .param("tenant", TenantContext.require())
                .param("entity", project.legalEntityId())
                .param("project", projectId)
                .param("seq", seq)
                .param("name", r.name().trim())
                .param("description", Delivery.blankToNull(r.description()))
                .param("due", r.dueDate())
                .param("amount", r.amount().setScale(2, RoundingMode.HALF_UP))
                .param("tax", r.taxCode() == null ? "B" : r.taxCode())
                .update();
        return milestones(projectId);
    }

    @PutMapping("/milestones/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Milestone> updateMilestone(@PathVariable UUID projectId, @PathVariable UUID id,
            @Valid @RequestBody MilestoneRequest r) {
        Milestone m = milestone(projectId, id);
        validate(r.amount(), r.taxCode());
        if (m.invoiceId() != null && (r.amount().compareTo(m.amount()) != 0 || !m.taxCode().equals(taxOr(r.taxCode(), m.taxCode())))) {
            throw Delivery.unprocessable("\"" + m.name() + "\" has been invoiced, so its amount cannot change");
        }
        jdbc.sql("""
                UPDATE project_milestones SET name = :name, description = :description, due_date = :due,
                       amount = :amount, tax_code = :tax, seq = :seq
                WHERE id = :id
                """)
                .param("id", id)
                .param("name", r.name().trim())
                .param("description", Delivery.blankToNull(r.description()))
                .param("due", r.dueDate())
                .param("amount", r.amount().setScale(2, RoundingMode.HALF_UP))
                .param("tax", taxOr(r.taxCode(), m.taxCode()))
                .param("seq", r.seq() == null ? m.seq() : r.seq())
                .update();
        return milestones(projectId);
    }

    @DeleteMapping("/milestones/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Milestone> deleteMilestone(@PathVariable UUID projectId, @PathVariable UUID id) {
        Milestone m = milestone(projectId, id);
        int billings = jdbc.sql("SELECT count(*) FROM project_billings WHERE milestone_id = :id").param("id", id)
                .query(Integer.class).single();
        if (billings > 0) {
            throw Delivery.unprocessable("\"" + m.name() + "\" has been invoiced, so it cannot be removed");
        }
        jdbc.sql("DELETE FROM project_milestones WHERE id = :id").param("id", id).update();
        return milestones(projectId);
    }

    /** Marks a milestone delivered and accepted by the customer, so it can be invoiced; or back. */
    @PostMapping("/milestones/{id}/accept")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Milestone> accept(@PathVariable UUID projectId, @PathVariable UUID id,
            @RequestBody(required = false) Acceptance a) {
        milestone(projectId, id);
        jdbc.sql("UPDATE project_milestones SET status = 'READY', accepted_on = :on, acceptance_note = :note WHERE id = :id")
                .param("on", a == null || a.acceptedOn() == null ? LocalDate.now() : a.acceptedOn())
                .param("note", a == null ? null : Delivery.blankToNull(a.note()))
                .param("id", id)
                .update();
        return milestones(projectId);
    }

    @PostMapping("/milestones/{id}/reopen")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Milestone> reopen(@PathVariable UUID projectId, @PathVariable UUID id) {
        Milestone m = milestone(projectId, id);
        if (m.invoiceId() != null) {
            throw Delivery.unprocessable("\"" + m.name() + "\" has been invoiced");
        }
        jdbc.sql("UPDATE project_milestones SET status = 'PENDING', accepted_on = NULL, acceptance_note = NULL WHERE id = :id")
                .param("id", id)
                .update();
        return milestones(projectId);
    }

    @PostMapping("/milestones/{id}/invoice")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public Billing invoiceMilestone(@PathVariable UUID projectId, @PathVariable UUID id,
            @RequestBody(required = false) InvoiceRequest r) {
        lockProject(projectId);
        Milestone m = milestone(projectId, id);
        if (m.invoiceId() != null) {
            throw Delivery.unprocessable("\"" + m.name() + "\" is already on invoice " + m.invoiceNumber());
        }
        if (!m.status().equals("READY")) {
            throw Delivery.unprocessable("Mark \"" + m.name() + "\" as delivered and accepted before invoicing it");
        }
        String text = "Milestone " + m.seq() + ": " + m.name() + (m.description() == null ? "" : " - " + m.description());
        UUID invoice = draft(projectId, r, "Milestone " + m.seq(),
                List.of(line(text, BigDecimal.ONE, m.amount(), m.taxCode())));
        return record(projectId, "MILESTONE", invoice, m.id(), null, null, null, m.amount());
    }

    // ---- retainers ----------------------------------------------------------------------

    public record RetainerRequest(@NotBlank String description, @NotNull BigDecimal amount, String taxCode,
            String frequency, @NotNull LocalDate startDate, LocalDate endDate, BigDecimal includedHours,
            Boolean isActive) {
    }

    @PostMapping("/retainers")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Summary addRetainer(@PathVariable UUID projectId, @Valid @RequestBody RetainerRequest r) {
        var project = Delivery.project(jdbc, projectId);
        validateRetainer(r);
        jdbc.sql("""
                INSERT INTO project_retainers (tenant_id, legal_entity_id, project_id, description, amount, tax_code,
                    frequency, start_date, end_date, included_hours)
                VALUES (:tenant, :entity, :project, :description, :amount, :tax, :frequency, :start, :end, :hours)
                """)
                .param("tenant", TenantContext.require())
                .param("entity", project.legalEntityId())
                .param("project", projectId)
                .param("description", r.description().trim())
                .param("amount", r.amount().setScale(2, RoundingMode.HALF_UP))
                .param("tax", r.taxCode() == null ? "B" : r.taxCode())
                .param("frequency", r.frequency() == null ? "MONTHLY" : r.frequency())
                .param("start", r.startDate())
                .param("end", r.endDate())
                .param("hours", r.includedHours())
                .update();
        return get(projectId, null);
    }

    @PutMapping("/retainers/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Summary updateRetainer(@PathVariable UUID projectId, @PathVariable UUID id,
            @Valid @RequestBody RetainerRequest r) {
        requireRetainer(projectId, id);
        validateRetainer(r);
        int invoiced = jdbc.sql("SELECT count(*) FROM project_billings WHERE retainer_id = :id").param("id", id)
                .query(Integer.class).single();
        var current = jdbc.sql("SELECT start_date, frequency FROM project_retainers WHERE id = :id").param("id", id)
                .query((rs, n) -> new Object[] {rs.getObject(1, LocalDate.class), rs.getString(2)}).single();
        String frequency = r.frequency() == null ? (String) current[1] : r.frequency();
        if (invoiced > 0 && (!r.startDate().equals(current[0]) || !frequency.equals(current[1]))) {
            throw Delivery.unprocessable("Periods have been invoiced, so the start date and frequency stay as they are");
        }
        jdbc.sql("""
                UPDATE project_retainers SET description = :description, amount = :amount, tax_code = :tax,
                       frequency = :frequency, start_date = :start, end_date = :end, included_hours = :hours,
                       is_active = coalesce(:active, is_active)
                WHERE id = :id
                """)
                .param("id", id)
                .param("description", r.description().trim())
                .param("amount", r.amount().setScale(2, RoundingMode.HALF_UP))
                .param("tax", r.taxCode() == null ? "B" : r.taxCode())
                .param("frequency", frequency)
                .param("start", r.startDate())
                .param("end", r.endDate())
                .param("hours", r.includedHours())
                .param("active", r.isActive())
                .update();
        return get(projectId, null);
    }

    /** Invoices the retainer's next period that has not been invoiced. */
    @PostMapping("/retainers/{id}/invoice")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public Billing invoiceRetainer(@PathVariable UUID projectId, @PathVariable UUID id,
            @RequestBody(required = false) InvoiceRequest r) {
        lockProject(projectId);
        requireRetainer(projectId, id);
        Retainer ret = get(projectId, null).retainers().stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
        if (!ret.isActive()) {
            throw Delivery.unprocessable("This retainer is paused");
        }
        if (ret.nextPeriodStart() == null) {
            throw Delivery.unprocessable("Every period of this retainer has been invoiced");
        }
        // A part period at the end is charged pro rata by days.
        BigDecimal amount = ret.amount();
        LocalDate fullEnd = ret.nextPeriodStart().plusMonths(switch (ret.frequency()) {
            case "QUARTERLY" -> 3;
            case "ANNUALLY" -> 12;
            default -> 1;
        }).minusDays(1);
        if (ret.nextPeriodEnd().isBefore(fullEnd)) {
            long days = ret.nextPeriodStart().datesUntil(ret.nextPeriodEnd().plusDays(1)).count();
            long full = ret.nextPeriodStart().datesUntil(fullEnd.plusDays(1)).count();
            amount = amount.multiply(BigDecimal.valueOf(days)).divide(BigDecimal.valueOf(full), 2, RoundingMode.HALF_UP);
        }
        String text = ret.description() + ", " + ret.nextPeriodStart() + " to " + ret.nextPeriodEnd()
                + (ret.includedHours() == null ? "" : " (" + ret.includedHours().stripTrailingZeros().toPlainString()
                        + " support hours included)");
        UUID invoice = draft(projectId, r, ret.description(), List.of(line(text, BigDecimal.ONE, amount, ret.taxCode())));
        return record(projectId, "RETAINER", invoice, null, id, ret.nextPeriodStart(), ret.nextPeriodEnd(), amount);
    }

    // ---- time ------------------------------------------------------------------------------

    /** Invoices approved, billable hours not yet invoiced, up to a date, at each person's charge rate. */
    @PostMapping("/time/invoice")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public Billing invoiceTime(@PathVariable UUID projectId, @RequestBody(required = false) InvoiceRequest r) {
        lockProject(projectId);
        LocalDate to = r == null ? null : r.timeTo();
        List<UnbilledTime> time = unbilledTime(projectId, to);
        if (time.isEmpty()) {
            throw Delivery.unprocessable("There are no approved, billable hours to invoice");
        }
        List<String> noRate = time.stream().filter(t -> t.chargeRate() == null).map(UnbilledTime::staffName).toList();
        if (!noRate.isEmpty()) {
            throw Delivery.unprocessable("Set a charge rate for " + String.join(", ", noRate)
                    + " (hours already recorded keep the rate they were recorded at, so remove and re-enter them)");
        }
        List<DocumentMath.LineInput> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        LocalDate first = null;
        LocalDate last = null;
        for (UnbilledTime t : time) {
            lines.add(line(t.staffName() + ", " + t.firstDate() + " to " + t.lastDate() + " (hours)", t.hours(),
                    t.chargeRate(), "B"));
            total = total.add(t.amount());
            first = first == null || t.firstDate().isBefore(first) ? t.firstDate() : first;
            last = last == null || t.lastDate().isAfter(last) ? t.lastDate() : last;
        }
        UUID invoice = draft(projectId, r, "Time to " + last, lines);
        Billing b = record(projectId, "TIME", invoice, null, null, first, last, total);
        jdbc.sql("""
                UPDATE timesheet_entries t SET billing_id = :billing
                WHERE t.project_id = :id AND t.status = 'APPROVED' AND t.billable
                  AND (CAST(:to AS date) IS NULL OR t.work_date <= :to)
                  AND (t.billing_id IS NULL OR NOT EXISTS (
                        SELECT 1 FROM project_billings pb JOIN sales_invoices si ON si.id = pb.invoice_id
                        WHERE pb.id = t.billing_id AND si.status <> 'CANCELLED'))
                """)
                .param("billing", b.id())
                .param("id", projectId)
                .param("to", to)
                .update();
        return b;
    }

    // ---- helpers -------------------------------------------------------------------------

    private UUID draft(UUID projectId, InvoiceRequest r, String reference, List<DocumentMath.LineInput> lines) {
        String reason = cannotBill(projectId);
        if (reason != null) {
            throw Delivery.unprocessable(reason);
        }
        var p = jdbc.sql("SELECT legal_entity_id, customer_id, business_line_id, number FROM projects WHERE id = :id")
                .param("id", projectId)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4)})
                .single();
        var entity = entities.require((UUID) p[0]);
        UUID id = invoices.createDraft(new SalesInvoiceService.InvoiceInput((UUID) p[0], (UUID) p[1],
                r == null ? null : r.invoiceDate(), null, entity.baseCurrency(), BigDecimal.ONE,
                p[3] + " · " + reference, null, (UUID) p[2], lines));
        ProjectLinks.assign(jdbc, ProjectLinks.DocumentType.INVOICE, id, projectId);
        return id;
    }

    private Billing record(UUID projectId, String kind, UUID invoice, UUID milestone, UUID retainer, LocalDate from,
            LocalDate to, BigDecimal amount) {
        var project = Delivery.project(jdbc, projectId);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO project_billings (id, tenant_id, legal_entity_id, project_id, kind, invoice_id, milestone_id,
                    retainer_id, period_start, period_end, amount, created_by)
                VALUES (:id, :tenant, :entity, :project, :kind, :invoice, :milestone, :retainer, :from, :to, :amount,
                    :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", project.legalEntityId())
                .param("project", projectId)
                .param("kind", kind)
                .param("invoice", invoice)
                .param("milestone", milestone)
                .param("retainer", retainer)
                .param("from", from)
                .param("to", to)
                .param("amount", amount)
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
        audit.record(AuthenticatedUser.userId(), "PROJECT_BILLED", "project", projectId,
                Map.of("kind", kind, "invoice", invoice.toString()));
        return jdbc.sql("""
                SELECT pb.id, pb.kind, pb.invoice_id, si.number AS invoice_number, si.status AS invoice_status,
                       si.invoice_date, coalesce(m.name, r.description, 'Time and materials') AS label,
                       pb.period_start, pb.period_end, pb.amount
                FROM project_billings pb JOIN sales_invoices si ON si.id = pb.invoice_id
                LEFT JOIN project_milestones m ON m.id = pb.milestone_id
                LEFT JOIN project_retainers r ON r.id = pb.retainer_id
                WHERE pb.id = :id
                """)
                .param("id", id)
                .query(Billing.class)
                .single();
    }

    private static DocumentMath.LineInput line(String description, BigDecimal quantity, BigDecimal price, String tax) {
        return new DocumentMath.LineInput(null, description, quantity, price, BigDecimal.ZERO, tax, null, null);
    }

    private void lockProject(UUID projectId) {
        jdbc.sql("SELECT id FROM projects WHERE id = :id FOR UPDATE").param("id", projectId).query(UUID.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Project not found"));
    }

    private Milestone milestone(UUID projectId, UUID id) {
        return milestones(projectId).stream().filter(m -> m.id().equals(id)).findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Milestone not found on this project"));
    }

    private void requireRetainer(UUID projectId, UUID id) {
        int n = jdbc.sql("SELECT count(*) FROM project_retainers WHERE id = :id AND project_id = :project")
                .param("id", id).param("project", projectId).query(Integer.class).single();
        if (n == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Retainer not found on this project");
        }
    }

    private static void validate(BigDecimal amount, String tax) {
        if (amount.signum() <= 0) {
            throw Delivery.unprocessable("Enter an amount above zero");
        }
        if (tax != null && !tax.matches("[A-E]")) {
            throw Delivery.unprocessable("Unknown tax code " + tax);
        }
    }

    private static void validateRetainer(RetainerRequest r) {
        validate(r.amount(), r.taxCode());
        if (r.frequency() != null && !List.of("MONTHLY", "QUARTERLY", "ANNUALLY").contains(r.frequency())) {
            throw Delivery.unprocessable("Choose monthly, quarterly or annually");
        }
        if (r.endDate() != null && r.endDate().isBefore(r.startDate())) {
            throw Delivery.unprocessable("The end date cannot be before the start date");
        }
    }

    private static String taxOr(String tax, String fallback) {
        return tax == null ? fallback : tax;
    }
}
