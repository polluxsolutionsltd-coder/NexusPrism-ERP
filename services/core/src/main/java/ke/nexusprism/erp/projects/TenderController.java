package ke.nexusprism.erp.projects;

import static ke.nexusprism.erp.projects.ProjectController.blankToNull;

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
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.documents.BusinessLines;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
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

/**
 * Tenders, from the opportunity through the bidding stages to the result. A lost tender
 * keeps the stage it reached, the reason and notes; a won tender becomes a project.
 */
@RestController
@RequestMapping("/api/v1/tenders")
public class TenderController {

    /** Bidding stages in order. */
    public static final List<String> STAGES = List.of("OPPORTUNITY", "BID_DECISION", "DOCUMENTS", "CLARIFICATION",
            "PREPARATION", "SUBMITTED", "OPENING", "EVALUATION", "AWARD");

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final SequenceService sequences;
    private final ProjectController projects;
    private final AuditService audit;

    public TenderController(JdbcClient jdbc, LegalEntityRepository entities, SequenceService sequences,
            ProjectController projects, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.sequences = sequences;
        this.projects = projects;
        this.audit = audit;
    }

    private static final String SELECT_SQL = """
            SELECT t.id, t.legal_entity_id, t.number, t.title, t.tender_ref, t.customer_id,
                   coalesce(c.name, t.buyer_name) AS buyer, t.buyer_name, t.business_line_id,
                   bl.name AS business_line_name, t.description, t.stage, t.status, t.closing_date, t.site_visit_date,
                   t.currency, t.estimated_value, t.bid_amount, t.bid_security_amount, t.bid_security_expiry,
                   t.quotation_id, q.number AS quotation_number, t.outcome_reason, t.outcome_notes, t.outcome_date,
                   t.winning_bidder, t.winning_amount, t.project_id, p.number AS project_number, t.created_at
            FROM tenders t
            LEFT JOIN customers c ON c.id = t.customer_id
            LEFT JOIN business_lines bl ON bl.id = t.business_line_id
            LEFT JOIN quotations q ON q.id = t.quotation_id
            LEFT JOIN projects p ON p.id = t.project_id
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public List<Tender> list(@RequestParam UUID entityId, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        return jdbc.sql(SELECT_SQL + """
                 WHERE t.legal_entity_id = :entity
                   AND (CAST(:status AS text) IS NULL OR t.status = :status)
                   AND (CAST(:businessLine AS uuid) IS NULL OR t.business_line_id = :businessLine)
                 ORDER BY CASE WHEN t.status = 'OPEN' THEN 0 ELSE 1 END, t.closing_date NULLS LAST, t.number DESC
                 LIMIT 500
                """)
                .param("entity", entityId)
                .param("status", blankToNull(status))
                .param("businessLine", businessLineId)
                .query(Tender.class)
                .list();
    }

    /**
     * How bidding has gone: tenders by result, the win rate of those decided, and where and
     * why the lost ones fell short. {@code from} and {@code to} filter on the result date.
     */
    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public Summary summary(@RequestParam UUID entityId, @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        entities.require(entityId);
        String where = """
                 WHERE legal_entity_id = :entity
                   AND (status = 'OPEN' OR ((CAST(:from AS date) IS NULL OR outcome_date >= :from)
                        AND (CAST(:to AS date) IS NULL OR outcome_date <= :to)))
                """;
        List<Count> byStatus = counts("SELECT status AS key, count(*) AS count FROM tenders" + where
                + " GROUP BY status", entityId, from, to);
        List<Count> lostByStage = counts("SELECT stage AS key, count(*) AS count FROM tenders" + where
                + " AND status = 'LOST' GROUP BY stage", entityId, from, to);
        List<Count> lostByReason = counts("SELECT outcome_reason AS key, count(*) AS count FROM tenders" + where
                + " AND status = 'LOST' GROUP BY outcome_reason ORDER BY count(*) DESC", entityId, from, to);
        long won = byStatus.stream().filter(c -> c.key().equals("WON")).mapToLong(Count::count).sum();
        long lost = byStatus.stream().filter(c -> c.key().equals("LOST")).mapToLong(Count::count).sum();
        BigDecimal winRate = won + lost == 0 ? null
                : BigDecimal.valueOf(won * 100).divide(BigDecimal.valueOf(won + lost), 1, java.math.RoundingMode.HALF_UP);
        lostByStage = lostByStage.stream()
                .sorted(java.util.Comparator.comparingInt(c -> STAGES.indexOf(c.key())))
                .toList();
        return new Summary(byStatus, winRate, lostByStage, lostByReason);
    }

    private List<Count> counts(String sql, UUID entityId, LocalDate from, LocalDate to) {
        return jdbc.sql(sql)
                .param("entity", entityId)
                .param("from", from)
                .param("to", to)
                .query(Count.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public TenderDetail get(@PathVariable UUID id) {
        Tender tender = find(id);
        List<ProjectController.Event> events = jdbc.sql("""
                SELECT e.id, e.kind, e.from_stage, e.to_stage, e.status, e.note, u.full_name AS created_by_name,
                       e.created_at
                FROM tender_events e LEFT JOIN users u ON u.id = e.created_by
                WHERE e.tender_id = :id ORDER BY e.id DESC
                """)
                .param("id", id)
                .query(ProjectController.Event.class)
                .list();
        return new TenderDetail(tender, events);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public TenderDetail create(@Valid @RequestBody TenderRequest r) {
        var entity = entities.require(r.entityId());
        String stage = r.stage() != null ? r.stage() : "OPPORTUNITY";
        requireStage(stage);
        checkBuyer(r);
        UUID businessLine = BusinessLines.requireActive(jdbc, r.businessLineId());
        requireQuotation(entity.id(), r.quotationId());
        UUID id = UUID.randomUUID();
        String number = sequences.next(entity.id(), "TND");
        jdbc.sql("""
                INSERT INTO tenders (id, tenant_id, legal_entity_id, number, title, tender_ref, customer_id, buyer_name,
                    business_line_id, description, stage, closing_date, site_visit_date, currency, estimated_value,
                    bid_amount, bid_security_amount, bid_security_expiry, quotation_id, created_by)
                VALUES (:id, :tenant, :entity, :number, :title, :ref, :customer, :buyer, :businessLine, :description,
                    :stage, :closing, :siteVisit, :currency, :estimated, :bid, :security, :securityExpiry, :quotation,
                    :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", entity.id())
                .param("number", number)
                .param("title", r.title().trim())
                .param("ref", blankToNull(r.tenderRef()))
                .param("customer", r.customerId())
                .param("buyer", blankToNull(r.buyerName()))
                .param("businessLine", businessLine)
                .param("description", blankToNull(r.description()))
                .param("stage", stage)
                .param("closing", r.closingDate())
                .param("siteVisit", r.siteVisitDate())
                .param("currency", currency(r.currency(), entity.baseCurrency()))
                .param("estimated", r.estimatedValue())
                .param("bid", r.bidAmount())
                .param("security", r.bidSecurityAmount())
                .param("securityExpiry", r.bidSecurityExpiry())
                .param("quotation", r.quotationId())
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
        event(entity.id(), id, "CREATED", null, stage, "OPEN", r.notes());
        audit.record(AuthenticatedUser.userId(), "TENDER_CREATED", "tender", id, Map.of("number", number));
        return get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public TenderDetail update(@PathVariable UUID id, @Valid @RequestBody TenderRequest r) {
        Tender current = find(id);
        checkBuyer(r);
        UUID businessLine = java.util.Objects.equals(r.businessLineId(), current.businessLineId())
                ? current.businessLineId() : BusinessLines.requireActive(jdbc, r.businessLineId());
        requireQuotation(current.legalEntityId(), r.quotationId());
        jdbc.sql("""
                UPDATE tenders SET title = :title, tender_ref = :ref, customer_id = :customer, buyer_name = :buyer,
                       business_line_id = :businessLine, description = :description, closing_date = :closing,
                       site_visit_date = :siteVisit, currency = :currency, estimated_value = :estimated,
                       bid_amount = :bid, bid_security_amount = :security, bid_security_expiry = :securityExpiry,
                       quotation_id = :quotation
                WHERE id = :id
                """)
                .param("id", id)
                .param("title", r.title().trim())
                .param("ref", blankToNull(r.tenderRef()))
                .param("customer", r.customerId())
                .param("buyer", blankToNull(r.buyerName()))
                .param("businessLine", businessLine)
                .param("description", blankToNull(r.description()))
                .param("closing", r.closingDate())
                .param("siteVisit", r.siteVisitDate())
                .param("currency", currency(r.currency(), current.currency()))
                .param("estimated", r.estimatedValue())
                .param("bid", r.bidAmount())
                .param("security", r.bidSecurityAmount())
                .param("securityExpiry", r.bidSecurityExpiry())
                .param("quotation", r.quotationId())
                .update();
        audit.record(AuthenticatedUser.userId(), "TENDER_UPDATED", "tender", id, Map.of("number", current.number()));
        return get(id);
    }

    @PostMapping("/{id}/stage")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public TenderDetail moveStage(@PathVariable UUID id, @Valid @RequestBody ProjectController.StageChange r) {
        Tender current = lockOpen(id);
        requireStage(r.stage());
        if (current.stage().equals(r.stage())) {
            if (blankToNull(r.note()) != null) {
                event(current.legalEntityId(), id, "NOTE", null, null, null, r.note());
            }
            return get(id);
        }
        jdbc.sql("UPDATE tenders SET stage = :stage WHERE id = :id").param("stage", r.stage()).param("id", id).update();
        event(current.legalEntityId(), id, "STAGE", current.stage(), r.stage(), null, r.note());
        audit.record(AuthenticatedUser.userId(), "TENDER_STAGE", "tender", id,
                Map.of("from", current.stage(), "to", r.stage()));
        return get(id);
    }

    /**
     * Records the result. LOST, NOT_BID and CANCELLED keep the stage reached and need a
     * reason; WON creates the project that carries the work through implementation and support.
     */
    @PostMapping("/{id}/result")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public TenderDetail recordResult(@PathVariable UUID id, @Valid @RequestBody ResultRequest r) {
        Tender current = lockOpen(id);
        boolean won = r.status().equals("WON");
        if (!won && r.reason() == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Say why the tender was not secured");
        }
        LocalDate date = r.date() != null ? r.date() : LocalDate.now();
        UUID projectId = null;
        if (won) {
            UUID customerId = r.customerId() != null ? r.customerId() : current.customerId();
            if (customerId == null) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "Choose the customer record for " + current.buyer() + " before marking the tender won");
            }
            var p = r.project();
            BigDecimal contract = p != null && p.contractValue() != null ? p.contractValue()
                    : r.winningAmount() != null ? r.winningAmount() : current.bidAmount();
            var request = new ProjectController.ProjectRequest(current.legalEntityId(),
                    p != null && p.name() != null && !p.name().isBlank() ? p.name() : current.title(),
                    current.description(), "TENDER", customerId, current.businessLineId(), null,
                    p == null ? null : p.manager(), p != null && p.startDate() != null ? p.startDate() : date,
                    p == null ? null : p.targetDate(), p == null ? null : p.supportUntil(), contract,
                    p == null ? null : p.budget(), "From tender " + current.number(), current.bidAmount());
            jdbc.sql("UPDATE tenders SET customer_id = :customer WHERE id = :id")
                    .param("customer", customerId).param("id", id).update();
            projectId = projects.insert(current.legalEntityId(), request, "TENDER", "DESIGN", id);
            if (current.quotationId() != null) {
                jdbc.sql("UPDATE quotations SET project_id = :project WHERE id = :id AND project_id IS NULL")
                        .param("project", projectId).param("id", current.quotationId()).update();
                // The bid was accepted.
                jdbc.sql("UPDATE quotations SET status = 'ACCEPTED' WHERE id = :id AND status IN ('DRAFT', 'SENT')")
                        .param("id", current.quotationId()).update();
            }
        }
        jdbc.sql("""
                UPDATE tenders SET status = :status, stage = :stage, outcome_reason = :reason, outcome_notes = :notes,
                       outcome_date = :date, winning_bidder = :winner, winning_amount = :winningAmount,
                       project_id = :project
                WHERE id = :id
                """)
                .param("status", r.status())
                .param("stage", won ? "AWARD" : current.stage())
                .param("reason", won ? null : r.reason())
                .param("notes", blankToNull(r.notes()))
                .param("date", date)
                .param("winner", blankToNull(r.winningBidder()))
                .param("winningAmount", r.winningAmount())
                .param("project", projectId)
                .param("id", id)
                .update();
        event(current.legalEntityId(), id, "RESULT", current.stage(), won ? "AWARD" : null, r.status(), r.notes());
        audit.record(AuthenticatedUser.userId(), "TENDER_" + r.status(), "tender", id,
                Map.of("number", current.number(), "stage", current.stage()));
        return get(id);
    }

    /** Opens a closed tender again, e.g. a cancelled tender re-advertised. Won tenders stay won. */
    @PostMapping("/{id}/reopen")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public TenderDetail reopen(@PathVariable UUID id, @RequestBody(required = false) ProjectController.Note r) {
        Tender current = lock(id);
        if (current.status().equals("OPEN")) {
            throw new ApiException(HttpStatus.CONFLICT, "Tender " + current.number() + " is already open");
        }
        if (current.status().equals("WON")) {
            throw new ApiException(HttpStatus.CONFLICT, "Tender " + current.number()
                    + " was won and carries on as project " + current.projectNumber());
        }
        jdbc.sql("""
                UPDATE tenders SET status = 'OPEN', outcome_reason = NULL, outcome_date = NULL, winning_bidder = NULL,
                       winning_amount = NULL
                WHERE id = :id
                """).param("id", id).update();
        event(current.legalEntityId(), id, "REOPENED", null, current.stage(), "OPEN", r == null ? null : r.note());
        audit.record(AuthenticatedUser.userId(), "TENDER_REOPENED", "tender", id, Map.of("number", current.number()));
        return get(id);
    }

    @PostMapping("/{id}/notes")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public TenderDetail addNote(@PathVariable UUID id, @Valid @RequestBody ProjectController.Note r) {
        Tender current = find(id);
        event(current.legalEntityId(), id, "NOTE", null, null, null, r.note());
        return get(id);
    }

    // ---- helpers ---------------------------------------------------------------------------

    private Tender find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE t.id = :id")
                .param("id", id)
                .query(Tender.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Tender not found"));
    }

    private Tender lock(UUID id) {
        jdbc.sql("SELECT 1 FROM tenders WHERE id = :id FOR UPDATE").param("id", id).query(Integer.class).optional();
        return find(id);
    }

    private Tender lockOpen(UUID id) {
        Tender t = lock(id);
        if (!t.status().equals("OPEN")) {
            throw new ApiException(HttpStatus.CONFLICT, "Tender " + t.number() + " is closed ("
                    + t.status().toLowerCase().replace('_', ' ') + "); reopen it first");
        }
        return t;
    }

    private void event(UUID entityId, UUID tenderId, String kind, String fromStage, String toStage, String status,
            String note) {
        jdbc.sql("""
                INSERT INTO tender_events (tenant_id, legal_entity_id, tender_id, kind, from_stage, to_stage, status,
                    note, created_by)
                VALUES (:tenant, :entity, :tender, :kind, :from, :to, :status, :note, :user)
                """)
                .param("tenant", TenantContext.require())
                .param("entity", entityId)
                .param("tender", tenderId)
                .param("kind", kind)
                .param("from", fromStage)
                .param("to", toStage)
                .param("status", status)
                .param("note", blankToNull(note))
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
    }

    private void checkBuyer(TenderRequest r) {
        if (r.customerId() == null && blankToNull(r.buyerName()) == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Choose the buyer from your customers, or type the procuring entity's name");
        }
        if (r.customerId() != null && jdbc.sql("SELECT count(*) FROM customers WHERE id = :id")
                .param("id", r.customerId()).query(Integer.class).single() == 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Customer not found");
        }
    }

    private void requireQuotation(UUID entityId, UUID quotationId) {
        if (quotationId != null && jdbc.sql("SELECT count(*) FROM quotations WHERE id = :id AND legal_entity_id = :entity")
                .param("id", quotationId).param("entity", entityId).query(Integer.class).single() == 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Quotation not found in this company");
        }
    }

    private static void requireStage(String stage) {
        if (!STAGES.contains(stage)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Unknown tender stage " + stage);
        }
    }

    private static String currency(String requested, String fallback) {
        return requested == null || requested.isBlank() ? fallback : requested.trim().toUpperCase();
    }

    // ---- records ---------------------------------------------------------------------------

    public record TenderRequest(@NotNull UUID entityId, @NotBlank String title, String tenderRef, UUID customerId,
            String buyerName, UUID businessLineId, String description, String stage, LocalDate closingDate,
            LocalDate siteVisitDate, @Pattern(regexp = "[A-Za-z]{3}") String currency, BigDecimal estimatedValue,
            BigDecimal bidAmount, BigDecimal bidSecurityAmount, LocalDate bidSecurityExpiry, UUID quotationId,
            String notes) {
    }

    /** Optional details for the project a won tender becomes. */
    public record ProjectDetails(String name, String manager, LocalDate startDate, LocalDate targetDate,
            LocalDate supportUntil, BigDecimal contractValue, BigDecimal budget) {
    }

    public record ResultRequest(@NotNull @Pattern(regexp = "WON|LOST|NOT_BID|CANCELLED") String status,
            @Pattern(regexp = "PRICE|TECHNICAL|DOCUMENTS|EXPERIENCE|LATE_SUBMISSION|BID_SECURITY|CAPACITY"
                    + "|BUYER_CANCELLED|NOT_PURSUED|OTHER") String reason,
            String notes, LocalDate date, String winningBidder, BigDecimal winningAmount, UUID customerId,
            ProjectDetails project) {
    }

    public record Tender(UUID id, UUID legalEntityId, String number, String title, String tenderRef,
            UUID customerId, String buyer, String buyerName, UUID businessLineId, String businessLineName,
            String description, String stage, String status, LocalDate closingDate, LocalDate siteVisitDate,
            String currency, BigDecimal estimatedValue, BigDecimal bidAmount, BigDecimal bidSecurityAmount,
            LocalDate bidSecurityExpiry, UUID quotationId, String quotationNumber, String outcomeReason,
            String outcomeNotes, LocalDate outcomeDate, String winningBidder, BigDecimal winningAmount,
            UUID projectId, String projectNumber, OffsetDateTime createdAt) {
    }

    public record TenderDetail(Tender tender, List<ProjectController.Event> events) {
    }

    public record Count(String key, long count) {
    }

    public record Summary(List<Count> byStatus, BigDecimal winRate, List<Count> lostByStage,
            List<Count> lostByReason) {
    }
}
