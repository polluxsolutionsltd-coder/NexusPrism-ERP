package ke.nexusprism.erp.projects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.inventory.StockDocumentService;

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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Material requisitions: a site asks the store for materials for a project, a manager
 * approves, and the store issues against it (in one go or in parts). Each issue is an
 * ordinary stock issue to the project, so it is costed and posted like any other.
 */
@RestController
@RequestMapping("/api/v1/projects/requisitions")
public class RequisitionController {

    private final JdbcClient jdbc;
    private final SequenceService sequences;
    private final StockDocumentService documents;
    private final AuditService audit;

    public RequisitionController(JdbcClient jdbc, SequenceService sequences, StockDocumentService documents,
            AuditService audit) {
        this.jdbc = jdbc;
        this.sequences = sequences;
        this.documents = documents;
        this.audit = audit;
    }

    public record Header(UUID id, UUID legalEntityId, String number, UUID projectId, String projectNumber,
            String projectName, UUID warehouseId, String warehouseCode, String warehouseName, LocalDate neededBy,
            String status, String notes, String decisionNote, String requestedByName, OffsetDateTime requestedAt,
            String decidedByName, OffsetDateTime decidedAt, BigDecimal requested, BigDecimal issued) {
    }

    public record Line(long id, int lineNo, UUID itemId, String itemCode, String itemName, String unit,
            String tracking, Long boqLineId, String boqDescription, BigDecimal quantity, BigDecimal issued,
            BigDecimal inStock) {
    }

    public record Issue(UUID id, String number, LocalDate docDate, String warehouseCode, BigDecimal totalValue) {
    }

    public record Requisition(Header header, List<Line> lines, List<Issue> issues) {
    }

    public record LineInput(@NotNull UUID itemId, Long boqLineId, @NotNull BigDecimal quantity) {
    }

    public record CreateRequest(@NotNull UUID projectId, @NotNull UUID warehouseId, LocalDate neededBy, String notes,
            List<@Valid LineInput> lines) {
    }

    public record Decision(String note) {
    }

    public record IssueLine(@NotNull Long lineId, @NotNull BigDecimal quantity, List<String> serials, UUID reelId) {
    }

    public record IssueRequest(LocalDate date, UUID warehouseId, String notes, List<@Valid IssueLine> lines) {
    }

    private static final String HEADER_SQL = """
            SELECT m.id, m.legal_entity_id, m.number, m.project_id, p.number AS project_number, p.name AS project_name,
                   m.warehouse_id, w.code AS warehouse_code, w.name AS warehouse_name, m.needed_by, m.status, m.notes,
                   m.decision_note, ru.full_name AS requested_by_name, m.requested_at, du.full_name AS decided_by_name,
                   m.decided_at,
                   (SELECT coalesce(sum(quantity), 0) FROM material_requisition_lines WHERE requisition_id = m.id) AS requested,
                   (SELECT coalesce(sum(issued), 0) FROM material_requisition_lines WHERE requisition_id = m.id) AS issued
            FROM material_requisitions m
            JOIN projects p ON p.id = m.project_id
            JOIN warehouses w ON w.id = m.warehouse_id
            LEFT JOIN users ru ON ru.id = m.requested_by
            LEFT JOIN users du ON du.id = m.decided_by
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('projects.read') or hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public List<Header> list(@RequestParam UUID entityId, @RequestParam(required = false) UUID projectId,
            @RequestParam(required = false) String status) {
        return jdbc.sql(HEADER_SQL + """
                WHERE m.legal_entity_id = :entity
                  AND (CAST(:project AS uuid) IS NULL OR m.project_id = :project)
                  AND (CAST(:status AS text) IS NULL
                       OR m.status = :status
                       OR (:status = 'OPEN' AND m.status IN ('SUBMITTED', 'APPROVED', 'PARTLY_ISSUED')))
                ORDER BY m.requested_at DESC
                """)
                .param("entity", entityId)
                .param("project", projectId)
                .param("status", Delivery.blankToNull(status))
                .query(Header.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.read') or hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public Requisition get(@PathVariable UUID id) {
        Header h = header(id);
        List<Line> lines = jdbc.sql("""
                SELECT l.id, l.line_no, l.item_id, i.code AS item_code, i.name AS item_name, i.unit, i.tracking,
                       l.boq_line_id, b.description AS boq_description, l.quantity, l.issued,
                       coalesce((SELECT quantity FROM stock_balances sb
                                 WHERE sb.warehouse_id = :warehouse AND sb.item_id = l.item_id), 0) AS in_stock
                FROM material_requisition_lines l
                JOIN items i ON i.id = l.item_id
                LEFT JOIN project_boq_lines b ON b.id = l.boq_line_id
                WHERE l.requisition_id = :id ORDER BY l.line_no
                """)
                .param("id", id)
                .param("warehouse", h.warehouseId())
                .query(Line.class)
                .list();
        List<Issue> issues = jdbc.sql("""
                SELECT d.id, d.number, d.doc_date, w.code AS warehouse_code, d.total_value
                FROM stock_documents d JOIN warehouses w ON w.id = d.warehouse_id
                WHERE d.requisition_id = :id ORDER BY d.doc_date, d.number
                """)
                .param("id", id)
                .query(Issue.class)
                .list();
        return new Requisition(h, lines, issues);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Requisition create(@Valid @RequestBody CreateRequest r) {
        var project = Delivery.running(jdbc, r.projectId());
        var warehouse = jdbc.sql("SELECT legal_entity_id, is_active FROM warehouses WHERE id = :id")
                .param("id", r.warehouseId())
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getBoolean(2)})
                .optional()
                .orElseThrow(() -> Delivery.unprocessable("Warehouse not found"));
        if (!warehouse[0].equals(project.legalEntityId()) || !(Boolean) warehouse[1]) {
            throw Delivery.unprocessable("Choose an open warehouse of the project's company");
        }
        if (r.lines() == null || r.lines().isEmpty()) {
            throw Delivery.unprocessable("Add at least one item");
        }
        UUID id = UUID.randomUUID();
        String number = sequences.next(project.legalEntityId(), "REQ");
        jdbc.sql("""
                INSERT INTO material_requisitions (id, tenant_id, legal_entity_id, number, project_id, warehouse_id,
                    needed_by, notes, requested_by)
                VALUES (:id, :tenant, :entity, :number, :project, :warehouse, :needed, :notes, :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", project.legalEntityId())
                .param("number", number)
                .param("project", project.id())
                .param("warehouse", r.warehouseId())
                .param("needed", r.neededBy())
                .param("notes", Delivery.blankToNull(r.notes()))
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
        int lineNo = 0;
        for (LineInput l : r.lines()) {
            lineNo++;
            final int n = lineNo;
            if (l.quantity().signum() <= 0) {
                throw Delivery.unprocessable("Line " + lineNo + ": enter a quantity above zero");
            }
            String kind = jdbc.sql("SELECT kind FROM items WHERE id = :id").param("id", l.itemId())
                    .query(String.class).optional()
                    .orElseThrow(() -> Delivery.unprocessable("Line " + n + ": item not found"));
            if (!kind.equals("STOCK")) {
                throw Delivery.unprocessable("Line " + lineNo + ": only stock items can be requisitioned");
            }
            if (l.boqLineId() != null) {
                boolean onProject = jdbc.sql("SELECT count(*) FROM project_boq_lines WHERE id = :id AND project_id = :project")
                        .param("id", l.boqLineId()).param("project", project.id())
                        .query(Integer.class).single() > 0;
                if (!onProject) {
                    throw Delivery.unprocessable("Line " + lineNo + ": that BOQ line is not on this project");
                }
            }
            jdbc.sql("""
                    INSERT INTO material_requisition_lines (tenant_id, legal_entity_id, requisition_id, line_no, item_id,
                        boq_line_id, quantity)
                    VALUES (:tenant, :entity, :req, :lineNo, :item, :boq, :quantity)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", project.legalEntityId())
                    .param("req", id)
                    .param("lineNo", lineNo)
                    .param("item", l.itemId())
                    .param("boq", l.boqLineId())
                    .param("quantity", l.quantity())
                    .update();
        }
        audit.record(AuthenticatedUser.userId(), "REQUISITION_SUBMITTED", "material_requisition", id,
                Map.of("number", number, "project", project.number()));
        return get(id);
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAuthority('projects.approve')")
    @Transactional
    public Requisition approve(@PathVariable UUID id, @RequestBody(required = false) Decision d) {
        decide(id, "SUBMITTED", "APPROVED", d == null ? null : d.note());
        return get(id);
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAuthority('projects.approve')")
    @Transactional
    public Requisition reject(@PathVariable UUID id, @RequestBody(required = false) Decision d) {
        if (d == null || Delivery.blankToNull(d.note()) == null) {
            throw Delivery.unprocessable("Say why the requisition is rejected");
        }
        decide(id, "SUBMITTED", "REJECTED", d.note());
        return get(id);
    }

    /**
     * Withdraws a requisition. Once some of it has been issued, cancelling closes it short:
     * what was issued stands and the rest is no longer expected.
     */
    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Requisition cancel(@PathVariable UUID id, @RequestBody(required = false) Decision d) {
        Header h = lock(id);
        if (!List.of("SUBMITTED", "APPROVED", "PARTLY_ISSUED").contains(h.status())) {
            throw Delivery.unprocessable(h.number() + " is already " + h.status().toLowerCase().replace('_', ' '));
        }
        String to = h.issued().signum() > 0 ? "ISSUED" : "CANCELLED";
        jdbc.sql("UPDATE material_requisitions SET status = :status, decision_note = coalesce(:note, decision_note) WHERE id = :id")
                .param("status", to)
                .param("note", d == null ? null : Delivery.blankToNull(d.note()))
                .param("id", id)
                .update();
        audit.record(AuthenticatedUser.userId(), "REQUISITION_" + to, "material_requisition", id,
                Map.of("number", h.number()));
        return get(id);
    }

    /** Issues stock against an approved requisition, from its warehouse or another one. */
    @PostMapping("/{id}/issue")
    @PreAuthorize("hasAuthority('inventory.manage')")
    @Transactional
    public Requisition issue(@PathVariable UUID id, @Valid @RequestBody IssueRequest r) {
        Header h = lock(id);
        if (!h.status().equals("APPROVED") && !h.status().equals("PARTLY_ISSUED")) {
            throw Delivery.unprocessable(h.number() + " must be approved before stock is issued against it");
        }
        Delivery.running(jdbc, h.projectId());
        List<Line> lines = get(id).lines();
        List<StockDocumentService.LineInput> docLines = new ArrayList<>();
        List<Object[]> updates = new ArrayList<>();
        for (IssueLine il : r.lines() == null ? List.<IssueLine>of() : r.lines()) {
            if (il.quantity().signum() == 0) {
                continue;
            }
            Line line = lines.stream().filter(l -> l.id() == il.lineId()).findFirst()
                    .orElseThrow(() -> Delivery.unprocessable("That line is not on " + h.number()));
            if (il.quantity().signum() < 0 || il.quantity().compareTo(line.quantity().subtract(line.issued())) > 0) {
                throw Delivery.unprocessable(line.itemCode() + ": issue between 0 and "
                        + line.quantity().subtract(line.issued()).stripTrailingZeros().toPlainString() + " " + line.unit());
            }
            docLines.add(new StockDocumentService.LineInput(line.itemId(), il.quantity(), null, il.serials(), null,
                    il.reelId(), null));
            updates.add(new Object[] {line.id(), il.quantity()});
        }
        if (docLines.isEmpty()) {
            throw Delivery.unprocessable("Enter a quantity to issue on at least one line");
        }
        UUID warehouse = r.warehouseId() == null ? h.warehouseId() : r.warehouseId();
        UUID docId = documents.post(new StockDocumentService.DocumentInput(h.legalEntityId(), "ISSUE",
                r.date() == null ? LocalDate.now() : r.date(), warehouse, null, h.projectId(), null, null, h.number(),
                Delivery.blankToNull(r.notes()), docLines));
        jdbc.sql("UPDATE stock_documents SET requisition_id = :req WHERE id = :doc")
                .param("req", id)
                .param("doc", docId)
                .update();
        for (Object[] u : updates) {
            jdbc.sql("UPDATE material_requisition_lines SET issued = issued + :q WHERE id = :id")
                    .param("q", u[1])
                    .param("id", u[0])
                    .update();
        }
        boolean complete = jdbc.sql("""
                SELECT bool_and(issued >= quantity) FROM material_requisition_lines WHERE requisition_id = :id
                """).param("id", id).query(Boolean.class).single();
        jdbc.sql("UPDATE material_requisitions SET status = :status WHERE id = :id")
                .param("status", complete ? "ISSUED" : "PARTLY_ISSUED")
                .param("id", id)
                .update();
        return get(id);
    }

    private void decide(UUID id, String from, String to, String note) {
        Header h = lock(id);
        if (!h.status().equals(from)) {
            throw Delivery.unprocessable(h.number() + " is " + h.status().toLowerCase().replace('_', ' '));
        }
        if (to.equals("APPROVED")) {
            Delivery.running(jdbc, h.projectId());
        }
        jdbc.sql("""
                UPDATE material_requisitions SET status = :status, decision_note = :note, decided_by = :user,
                       decided_at = now()
                WHERE id = :id
                """)
                .param("status", to)
                .param("note", Delivery.blankToNull(note))
                .param("user", AuthenticatedUser.userIdOrNull())
                .param("id", id)
                .update();
        audit.record(AuthenticatedUser.userId(), "REQUISITION_" + to, "material_requisition", id,
                Map.of("number", h.number()));
    }

    private Header lock(UUID id) {
        jdbc.sql("SELECT id FROM material_requisitions WHERE id = :id FOR UPDATE").param("id", id)
                .query(UUID.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Requisition not found"));
        return header(id);
    }

    private Header header(UUID id) {
        return jdbc.sql(HEADER_SQL + " WHERE m.id = :id")
                .param("id", id)
                .query(Header.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Requisition not found"));
    }
}
