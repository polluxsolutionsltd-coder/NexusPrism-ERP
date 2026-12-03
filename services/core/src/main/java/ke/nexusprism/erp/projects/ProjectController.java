package ke.nexusprism.erp.projects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.accounting.Money;
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.documents.BusinessLines;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.projects.ProjectLinks.DocumentType;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.security.Permissions;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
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
 * Projects: company ideas from proof of concept, jobs customers bring in, and won tenders,
 * with their stages, history, linked documents and what they have earned and cost.
 */
@RestController
@RequestMapping("/api/v1/projects")
public class ProjectController {

    /** Stages in order. Company ideas start at IDEA; customer jobs at PROPOSAL; won tenders at DESIGN. */
    public static final List<String> STAGES = List.of("IDEA", "PROOF_OF_CONCEPT", "PROTOTYPE", "PILOT",
            "PROPOSAL", "DESIGN", "PROCUREMENT", "IMPLEMENTATION", "TESTING", "HANDOVER", "SUPPORT");

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final SequenceService sequences;
    private final AuditService audit;

    public ProjectController(JdbcClient jdbc, LegalEntityRepository entities, SequenceService sequences,
            AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.sequences = sequences;
        this.audit = audit;
    }

    /** Amounts are in the company's base currency, before VAT. */
    private static final String SELECT_SQL = """
            SELECT p.id, p.legal_entity_id, p.number, p.name, p.description, p.origin, p.customer_id,
                   c.name AS customer_name, p.tender_id, t.number AS tender_number, p.business_line_id,
                   bl.name AS business_line_name, p.stage, p.status, p.stop_reason, p.outcome_notes, p.manager,
                   p.start_date, p.target_date, p.closed_date, p.support_until, p.contract_value, p.quoted_value, p.budget,
                   coalesce((SELECT sum(round(i.subtotal * i.exchange_rate, 2)
                                        * CASE WHEN i.kind = 'CREDIT_NOTE' THEN -1 ELSE 1 END)
                             FROM sales_invoices i WHERE i.project_id = p.id AND i.status = 'POSTED'), 0) AS invoiced,
                   coalesce((SELECT sum(round(b.subtotal * b.exchange_rate, 2))
                             FROM supplier_bills b WHERE b.project_id = p.id AND b.status = 'POSTED'), 0) AS costs,
                   p.created_at
            FROM projects p
            LEFT JOIN customers c ON c.id = p.customer_id
            LEFT JOIN tenders t ON t.id = p.tender_id
            LEFT JOIN business_lines bl ON bl.id = p.business_line_id
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public List<Project> list(@RequestParam UUID entityId, @RequestParam(required = false) String status,
            @RequestParam(required = false) String origin, @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        return jdbc.sql(SELECT_SQL + """
                 WHERE p.legal_entity_id = :entity
                   AND (CAST(:status AS text) IS NULL OR p.status = :status)
                   AND (CAST(:origin AS text) IS NULL OR p.origin = :origin)
                   AND (CAST(:customer AS uuid) IS NULL OR p.customer_id = :customer)
                   AND (CAST(:businessLine AS uuid) IS NULL OR p.business_line_id = :businessLine)
                 ORDER BY CASE p.status WHEN 'ACTIVE' THEN 0 WHEN 'ON_HOLD' THEN 1 ELSE 2 END, p.number DESC
                 LIMIT 500
                """)
                .param("entity", entityId)
                .param("status", blankToNull(status))
                .param("origin", blankToNull(origin))
                .param("customer", customerId)
                .param("businessLine", businessLineId)
                .query(Project.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public ProjectDetail get(@PathVariable UUID id) {
        Project project = find(id);
        List<Event> events = jdbc.sql("""
                SELECT e.id, e.kind, e.from_stage, e.to_stage, e.status, e.note, u.full_name AS created_by_name,
                       e.created_at
                FROM project_events e LEFT JOIN users u ON u.id = e.created_by
                WHERE e.project_id = :id ORDER BY e.id DESC
                """)
                .param("id", id)
                .query(Event.class)
                .list();
        List<LinkedDocument> documents = jdbc.sql("""
                SELECT 'QUOTATION' AS type, q.id, q.number, q.quote_date AS date, c.name AS party_name, q.status,
                       q.currency, q.total, round(q.subtotal * q.exchange_rate, 2) AS base_net
                FROM quotations q JOIN customers c ON c.id = q.customer_id WHERE q.project_id = :id
                UNION ALL
                SELECT CASE WHEN i.kind = 'CREDIT_NOTE' THEN 'CREDIT_NOTE' ELSE 'INVOICE' END, i.id, i.number,
                       i.invoice_date, c.name, i.status, i.currency, i.total,
                       round(i.subtotal * i.exchange_rate, 2) * CASE WHEN i.kind = 'CREDIT_NOTE' THEN -1 ELSE 1 END
                FROM sales_invoices i JOIN customers c ON c.id = i.customer_id WHERE i.project_id = :id
                UNION ALL
                SELECT 'PURCHASE_ORDER', po.id, po.number, po.order_date, s.name, po.status, po.currency, po.total,
                       round(po.subtotal * po.exchange_rate, 2)
                FROM purchase_orders po JOIN suppliers s ON s.id = po.supplier_id WHERE po.project_id = :id
                UNION ALL
                SELECT 'BILL', b.id, b.number, b.bill_date, s.name, b.status, b.currency, b.total,
                       round(b.subtotal * b.exchange_rate, 2)
                FROM supplier_bills b JOIN suppliers s ON s.id = b.supplier_id WHERE b.project_id = :id
                ORDER BY date, number
                """)
                .param("id", id)
                .query(LinkedDocument.class)
                .list();
        return new ProjectDetail(project, financials(project), documents, events);
    }

    /**
     * What the project has earned and cost so far, before VAT and in base currency. Commission
     * is shown only to users who may see commissions; otherwise the margin leaves it out.
     */
    private Financials financials(Project p) {
        BigDecimal quoted = jdbc.sql("""
                SELECT coalesce(sum(round(subtotal * exchange_rate, 2)), 0) FROM quotations
                WHERE project_id = :id AND status IN ('SENT', 'ACCEPTED', 'INVOICED')
                """).param("id", p.id()).query(BigDecimal.class).single();
        BigDecimal onOrder = jdbc.sql("""
                SELECT coalesce(sum(greatest(po.subtotal - coalesce((SELECT sum(b.subtotal) FROM supplier_bills b
                        WHERE b.purchase_order_id = po.id AND b.status = 'POSTED'), 0), 0) * po.exchange_rate), 0)
                FROM purchase_orders po WHERE po.project_id = :id AND po.status = 'APPROVED'
                """).param("id", p.id()).query(BigDecimal.class).single();
        boolean seesCommission = hasAuthority(Permissions.COMMISSIONS_READ);
        BigDecimal commission = null;
        if (seesCommission) {
            commission = jdbc.sql("""
                    SELECT coalesce(sum(round(c.amount * (i.total - i.amount_credited) / nullif(i.total, 0), 2)), 0)
                    FROM commissions c JOIN sales_invoices i ON i.id = c.invoice_id
                    WHERE i.project_id = :id
                    """).param("id", p.id()).query(BigDecimal.class).single();
        }
        BigDecimal margin = p.invoiced().subtract(p.costs()).subtract(commission == null ? Money.ZERO : commission);
        BigDecimal budgetLeft = p.budget() == null ? null : p.budget().subtract(p.costs()).subtract(onOrder);
        return new Financials(Money.of(quoted), p.invoiced(), p.costs(), Money.of(onOrder), commission,
                seesCommission, margin, budgetLeft);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public ProjectDetail create(@Valid @RequestBody ProjectRequest r) {
        if ("TENDER".equals(r.origin())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Projects from tenders are created by marking the tender won");
        }
        var entity = entities.require(r.entityId());
        String origin = r.origin() == null ? "CUSTOMER" : r.origin();
        String stage = r.stage() != null ? r.stage() : origin.equals("INTERNAL") ? "IDEA" : "PROPOSAL";
        UUID id = insert(entity.id(), r, origin, stage, null);
        return get(id);
    }

    /** Inserts a project; used for new projects and for won tenders. */
    UUID insert(UUID entityId, ProjectRequest r, String origin, String stage, UUID tenderId) {
        requireStage(stage);
        if (!origin.equals("INTERNAL") && r.customerId() == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Choose the customer for this project");
        }
        requireCustomer(r.customerId());
        UUID businessLine = BusinessLines.requireActive(jdbc, r.businessLineId());
        UUID id = UUID.randomUUID();
        String number = sequences.next(entityId, "PRJ");
        jdbc.sql("""
                INSERT INTO projects (id, tenant_id, legal_entity_id, number, name, description, origin, customer_id,
                    tender_id, business_line_id, stage, manager, start_date, target_date, support_until,
                    contract_value, quoted_value, budget, created_by)
                VALUES (:id, :tenant, :entity, :number, :name, :description, :origin, :customer, :tender,
                    :businessLine, :stage, :manager, :start, :target, :support, :contract, :quoted, :budget, :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", entityId)
                .param("number", number)
                .param("name", r.name().trim())
                .param("description", blankToNull(r.description()))
                .param("origin", origin)
                .param("customer", r.customerId())
                .param("tender", tenderId)
                .param("businessLine", businessLine)
                .param("stage", stage)
                .param("manager", blankToNull(r.manager()))
                .param("start", r.startDate())
                .param("target", r.targetDate())
                .param("support", r.supportUntil())
                .param("contract", r.contractValue())
                .param("quoted", r.quotedValue())
                .param("budget", r.budget())
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
        event(entityId, id, "CREATED", null, stage, "ACTIVE", r.notes());
        audit.record(AuthenticatedUser.userId(), "PROJECT_CREATED", "project", id,
                Map.of("number", number, "origin", origin));
        return id;
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public ProjectDetail update(@PathVariable UUID id, @Valid @RequestBody ProjectRequest r) {
        Project current = find(id);
        // A company idea can become a customer job and back; a won tender stays a tender project.
        String origin = current.origin();
        if (r.origin() != null && !r.origin().equals(origin)) {
            if (origin.equals("TENDER") || r.origin().equals("TENDER")) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "Only projects from won tenders are tender projects");
            }
            origin = r.origin();
        }
        if (!origin.equals("INTERNAL") && r.customerId() == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Choose the customer for this project");
        }
        requireCustomer(r.customerId());
        UUID businessLine = java.util.Objects.equals(r.businessLineId(), current.businessLineId())
                ? current.businessLineId() : BusinessLines.requireActive(jdbc, r.businessLineId());
        jdbc.sql("""
                UPDATE projects SET name = :name, description = :description, origin = :origin,
                       customer_id = :customer, business_line_id = :businessLine, manager = :manager,
                       start_date = :start, target_date = :target, support_until = :support,
                       contract_value = :contract, quoted_value = :quoted, budget = :budget
                WHERE id = :id
                """)
                .param("id", id)
                .param("name", r.name().trim())
                .param("description", blankToNull(r.description()))
                .param("customer", r.customerId())
                .param("businessLine", businessLine)
                .param("manager", blankToNull(r.manager()))
                .param("start", r.startDate())
                .param("target", r.targetDate())
                .param("support", r.supportUntil())
                .param("origin", origin)
                .param("contract", r.contractValue())
                .param("quoted", r.quotedValue())
                .param("budget", r.budget())
                .update();
        audit.record(AuthenticatedUser.userId(), "PROJECT_UPDATED", "project", id, Map.of("number", current.number()));
        return get(id);
    }

    /** Moves the project to another stage, forwards or back. */
    @PostMapping("/{id}/stage")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public ProjectDetail moveStage(@PathVariable UUID id, @Valid @RequestBody StageChange r) {
        Project current = lock(id);
        requireStage(r.stage());
        if (current.status().equals("COMPLETED") || current.status().equals("STOPPED")) {
            throw new ApiException(HttpStatus.CONFLICT, "Project " + current.number() + " is "
                    + current.status().toLowerCase() + "; reopen it first");
        }
        if (current.stage().equals(r.stage())) {
            // Nothing to move; keep the note if one was written.
            if (blankToNull(r.note()) != null) {
                event(current.legalEntityId(), id, "NOTE", null, null, null, r.note());
            }
            return get(id);
        }
        jdbc.sql("UPDATE projects SET stage = :stage WHERE id = :id").param("stage", r.stage()).param("id", id).update();
        event(current.legalEntityId(), id, "STAGE", current.stage(), r.stage(), null, r.note());
        audit.record(AuthenticatedUser.userId(), "PROJECT_STAGE", "project", id,
                Map.of("from", current.stage(), "to", r.stage()));
        return get(id);
    }

    /**
     * Puts the project on hold, completes it, stops it (keeping the stage reached, with a
     * reason and notes), or makes it active again.
     */
    @PostMapping("/{id}/status")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public ProjectDetail setStatus(@PathVariable UUID id, @Valid @RequestBody StatusChange r) {
        Project current = lock(id);
        if (current.status().equals(r.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "Project " + current.number() + " is already "
                    + r.status().toLowerCase().replace('_', ' '));
        }
        boolean stopping = r.status().equals("STOPPED");
        if (stopping && r.reason() == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Say why the project stopped");
        }
        boolean closing = stopping || r.status().equals("COMPLETED");
        LocalDate closedDate = closing ? (r.date() != null ? r.date() : LocalDate.now()) : null;
        jdbc.sql("""
                UPDATE projects SET status = :status, stop_reason = :reason, closed_date = :closed,
                       outcome_notes = CASE WHEN :closing THEN :notes ELSE outcome_notes END
                WHERE id = :id
                """)
                .param("status", r.status())
                .param("reason", stopping ? r.reason() : null)
                .param("closed", closedDate)
                .param("closing", closing)
                .param("notes", blankToNull(r.notes()))
                .param("id", id)
                .update();
        event(current.legalEntityId(), id, "STATUS", current.stage(), null, r.status(),
                stopping ? reasonNote(r.reason(), r.notes()) : r.notes());
        audit.record(AuthenticatedUser.userId(), "PROJECT_" + r.status(), "project", id,
                Map.of("number", current.number(), "stage", current.stage()));
        return get(id);
    }

    @PostMapping("/{id}/notes")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public ProjectDetail addNote(@PathVariable UUID id, @Valid @RequestBody Note r) {
        Project current = find(id);
        event(current.legalEntityId(), id, "NOTE", null, null, null, r.note());
        return get(id);
    }

    /** Puts an existing quotation, invoice, credit note, purchase order or bill on the project. */
    @PostMapping("/{id}/documents")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public ProjectDetail link(@PathVariable UUID id, @Valid @RequestBody DocumentLink r) {
        Project current = find(id);
        ProjectLinks.assign(jdbc, documentType(r.type()), r.documentId(), id);
        audit.record(AuthenticatedUser.userId(), "PROJECT_DOCUMENT_LINKED", "project", id,
                Map.of("number", current.number(), "type", r.type(), "documentId", r.documentId()));
        return get(id);
    }

    @DeleteMapping("/{id}/documents/{type}/{documentId}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public ProjectDetail unlink(@PathVariable UUID id, @PathVariable String type, @PathVariable UUID documentId) {
        Project current = find(id);
        if (ProjectLinks.unassign(jdbc, documentType(type), documentId, id) == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "That document is not on project " + current.number());
        }
        audit.record(AuthenticatedUser.userId(), "PROJECT_DOCUMENT_UNLINKED", "project", id,
                Map.of("number", current.number(), "type", type, "documentId", documentId));
        return get(id);
    }

    // ---- helpers ---------------------------------------------------------------------------

    Project find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE p.id = :id")
                .param("id", id)
                .query(Project.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Project not found"));
    }

    private Project lock(UUID id) {
        jdbc.sql("SELECT 1 FROM projects WHERE id = :id FOR UPDATE").param("id", id).query(Integer.class).optional();
        return find(id);
    }

    void event(UUID entityId, UUID projectId, String kind, String fromStage, String toStage, String status,
            String note) {
        jdbc.sql("""
                INSERT INTO project_events (tenant_id, legal_entity_id, project_id, kind, from_stage, to_stage, status,
                    note, created_by)
                VALUES (:tenant, :entity, :project, :kind, :from, :to, :status, :note, :user)
                """)
                .param("tenant", TenantContext.require())
                .param("entity", entityId)
                .param("project", projectId)
                .param("kind", kind)
                .param("from", fromStage)
                .param("to", toStage)
                .param("status", status)
                .param("note", blankToNull(note))
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
    }

    private void requireCustomer(UUID customerId) {
        if (customerId != null && jdbc.sql("SELECT count(*) FROM customers WHERE id = :id")
                .param("id", customerId).query(Integer.class).single() == 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Customer not found");
        }
    }

    private static void requireStage(String stage) {
        if (!STAGES.contains(stage)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Unknown project stage " + stage);
        }
    }

    private static DocumentType documentType(String type) {
        String t = type == null ? "" : type.toUpperCase().replace('-', '_');
        if (t.equals("CREDIT_NOTE")) {
            return DocumentType.INVOICE;
        }
        try {
            return DocumentType.valueOf(t);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Unknown document type " + type);
        }
    }

    private static String reasonNote(String reason, String notes) {
        String label = reason.charAt(0) + reason.substring(1).toLowerCase().replace('_', ' ');
        return notes == null || notes.isBlank() ? label : label + ": " + notes.trim();
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static boolean hasAuthority(String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> permission.equals(a.getAuthority()));
    }

    // ---- records ---------------------------------------------------------------------------

    public record ProjectRequest(@NotNull UUID entityId, @NotBlank String name, String description,
            @Pattern(regexp = "INTERNAL|CUSTOMER|TENDER") String origin, UUID customerId, UUID businessLineId,
            String stage, String manager, LocalDate startDate, LocalDate targetDate, LocalDate supportUntil,
            BigDecimal contractValue, BigDecimal budget, String notes, BigDecimal quotedValue) {
    }

    public record StageChange(@NotBlank String stage, String note) {
    }

    public record StatusChange(@NotNull @Pattern(regexp = "ACTIVE|ON_HOLD|COMPLETED|STOPPED") String status,
            @Pattern(regexp = "NOT_FEASIBLE|FUNDING|CUSTOMER_DECLINED|LOST_TO_COMPETITOR|PRICE|PRIORITIES|OTHER")
            String reason, String notes, LocalDate date) {
    }

    public record Note(@NotBlank String note) {
    }

    public record DocumentLink(@NotBlank String type, @NotNull UUID documentId) {
    }

    public record Project(UUID id, UUID legalEntityId, String number, String name, String description,
            String origin, UUID customerId, String customerName, UUID tenderId, String tenderNumber,
            UUID businessLineId, String businessLineName, String stage, String status, String stopReason,
            String outcomeNotes, String manager, LocalDate startDate, LocalDate targetDate, LocalDate closedDate,
            LocalDate supportUntil, BigDecimal contractValue, BigDecimal quotedValue, BigDecimal budget,
            BigDecimal invoiced,
            BigDecimal costs, OffsetDateTime createdAt) {
    }

    /**
     * {@code invoiced} is posted invoices less credit notes; {@code costs} is posted bills;
     * {@code onOrder} is approved purchase orders not yet billed; {@code budgetLeft} is the
     * budget less costs and what is on order.
     */
    public record Financials(BigDecimal quoted, BigDecimal invoiced, BigDecimal costs, BigDecimal onOrder,
            BigDecimal commission, boolean commissionIncluded, BigDecimal margin, BigDecimal budgetLeft) {
    }

    public record LinkedDocument(String type, UUID id, String number, LocalDate date, String partyName,
            String status, String currency, BigDecimal total, BigDecimal baseNet) {
    }

    public record Event(long id, String kind, String fromStage, String toStage, String status, String note,
            String createdByName, OffsetDateTime createdAt) {
    }

    public record ProjectDetail(Project project, Financials financials, List<LinkedDocument> documents,
            List<Event> events) {
    }
}
