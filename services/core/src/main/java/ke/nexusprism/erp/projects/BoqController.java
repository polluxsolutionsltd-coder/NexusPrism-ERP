package ke.nexusprism.erp.projects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A project's bill of quantities: what it is expected to need and cost, line by line, with
 * how much of each line has been issued from stock or worked so far.
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/boq")
public class BoqController {

    static final Set<String> KINDS = Set.of("MATERIAL", "LABOUR", "SUBCONTRACT", "EQUIPMENT", "OTHER");

    private final JdbcClient jdbc;
    private final AuditService audit;

    public BoqController(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public record BoqLine(long id, int lineNo, String section, String kind, UUID itemId, String itemCode,
            String description, String unit, BigDecimal quantity, BigDecimal unitCost, BigDecimal unitPrice,
            BigDecimal costTotal, BigDecimal priceTotal, BigDecimal requested, BigDecimal issued, BigDecimal hours,
            boolean inUse) {
    }

    public record LineInput(Long id, String section, String kind, UUID itemId, String description, String unit,
            @NotNull BigDecimal quantity, BigDecimal unitCost, BigDecimal unitPrice) {
    }

    public record BoqRequest(List<@Valid LineInput> lines) {
    }

    @GetMapping
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public List<BoqLine> list(@PathVariable UUID projectId) {
        Delivery.project(jdbc, projectId);
        return lines(projectId);
    }

    List<BoqLine> lines(UUID projectId) {
        return jdbc.sql("""
                SELECT b.id, b.line_no, b.section, b.kind, b.item_id, i.code AS item_code, b.description, b.unit,
                       b.quantity, b.unit_cost, b.unit_price,
                       round(b.quantity * b.unit_cost, 2) AS cost_total, round(b.quantity * b.unit_price, 2) AS price_total,
                       coalesce(r.requested, 0) AS requested, coalesce(r.issued, 0) AS issued,
                       coalesce(t.hours, 0) AS hours,
                       (r.boq_line_id IS NOT NULL OR t.boq_line_id IS NOT NULL) AS in_use
                FROM project_boq_lines b
                LEFT JOIN items i ON i.id = b.item_id
                LEFT JOIN (SELECT l.boq_line_id,
                                  sum(l.quantity) FILTER (WHERE m.status NOT IN ('REJECTED', 'CANCELLED')) AS requested,
                                  sum(l.issued) AS issued
                           FROM material_requisition_lines l JOIN material_requisitions m ON m.id = l.requisition_id
                           WHERE m.project_id = :project AND l.boq_line_id IS NOT NULL
                           GROUP BY l.boq_line_id) r ON r.boq_line_id = b.id
                LEFT JOIN (SELECT boq_line_id, sum(hours) FILTER (WHERE status <> 'REJECTED') AS hours
                           FROM timesheet_entries WHERE project_id = :project AND boq_line_id IS NOT NULL
                           GROUP BY boq_line_id) t ON t.boq_line_id = b.id
                WHERE b.project_id = :project
                ORDER BY b.line_no
                """)
                .param("project", projectId)
                .query(BoqLine.class)
                .list();
    }

    /**
     * Replaces the BOQ with the lines given, in that order. Lines keep their id when sent back
     * with it; a line left out is removed, unless requisitions or hours are booked against it.
     */
    @PutMapping
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<BoqLine> replace(@PathVariable UUID projectId, @Valid @RequestBody BoqRequest r) {
        var project = Delivery.project(jdbc, projectId);
        List<LineInput> input = r.lines() == null ? List.of() : r.lines();
        Map<Long, BoqLine> existing = new java.util.HashMap<>();
        for (BoqLine l : lines(projectId)) {
            existing.put(l.id(), l);
        }
        Set<Long> kept = new HashSet<>();
        List<Object[]> rows = new ArrayList<>();
        int lineNo = 0;
        for (LineInput l : input) {
            lineNo++;
            if (l.id() != null) {
                if (!existing.containsKey(l.id())) {
                    throw Delivery.unprocessable("Line " + lineNo + " is not on this project's BOQ");
                }
                kept.add(l.id());
            }
            String kind = l.kind() == null ? "MATERIAL" : l.kind();
            if (!KINDS.contains(kind)) {
                throw Delivery.unprocessable("Line " + lineNo + ": unknown kind " + kind);
            }
            if (l.quantity() == null || l.quantity().signum() <= 0) {
                throw Delivery.unprocessable("Line " + lineNo + ": enter a quantity above zero");
            }
            BigDecimal cost = l.unitCost() == null ? BigDecimal.ZERO : l.unitCost();
            BigDecimal price = l.unitPrice() == null ? BigDecimal.ZERO : l.unitPrice();
            if (cost.signum() < 0 || price.signum() < 0) {
                throw Delivery.unprocessable("Line " + lineNo + ": costs and prices cannot be negative");
            }
            String description = Delivery.blankToNull(l.description());
            String unit = Delivery.blankToNull(l.unit());
            if (l.itemId() != null) {
                var item = jdbc.sql("SELECT name, unit FROM items WHERE id = :id")
                        .param("id", l.itemId())
                        .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)})
                        .optional()
                        .orElseThrow(() -> Delivery.unprocessable("Item not found"));
                description = description == null ? item[0] : description;
                unit = unit == null ? item[1] : unit;
            }
            if (description == null) {
                throw Delivery.unprocessable("Line " + lineNo + ": enter a description");
            }
            rows.add(new Object[] {l.id(), lineNo, Delivery.blankToNull(l.section()), kind, l.itemId(), description,
                    unit == null ? "pcs" : unit, l.quantity().setScale(3, RoundingMode.HALF_UP), cost, price});
        }
        for (BoqLine old : existing.values()) {
            if (!kept.contains(old.id())) {
                if (old.inUse()) {
                    throw Delivery.unprocessable("\"" + old.description()
                            + "\" has requisitions or hours booked against it, so it cannot be removed");
                }
                jdbc.sql("DELETE FROM project_boq_lines WHERE id = :id").param("id", old.id()).update();
            }
        }
        for (Object[] row : rows) {
            var params = new java.util.HashMap<String, Object>();
            params.put("id", row[0]);
            params.put("lineNo", row[1]);
            params.put("section", row[2]);
            params.put("kind", row[3]);
            params.put("item", row[4]);
            params.put("description", row[5]);
            params.put("unit", row[6]);
            params.put("quantity", row[7]);
            params.put("cost", row[8]);
            params.put("price", row[9]);
            if (row[0] == null) {
                params.put("tenant", TenantContext.require());
                params.put("entity", project.legalEntityId());
                params.put("project", projectId);
                jdbc.sql("""
                        INSERT INTO project_boq_lines (tenant_id, legal_entity_id, project_id, line_no, section, kind,
                            item_id, description, unit, quantity, unit_cost, unit_price)
                        VALUES (:tenant, :entity, :project, :lineNo, :section, :kind, :item, :description, :unit,
                            :quantity, :cost, :price)
                        """).params(params).update();
            } else {
                jdbc.sql("""
                        UPDATE project_boq_lines SET line_no = :lineNo, section = :section, kind = :kind,
                               item_id = :item, description = :description, unit = :unit, quantity = :quantity,
                               unit_cost = :cost, unit_price = :price
                        WHERE id = :id
                        """).params(params).update();
            }
        }
        audit.record(AuthenticatedUser.userId(), "PROJECT_BOQ_SAVED", "project", projectId,
                Map.of("lines", rows.size()));
        return lines(projectId);
    }
}
