package ke.nexusprism.erp.projects;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Job costing: a project's BOQ budget against what it has actually cost, from three sources.
 * <ul>
 * <li>Materials: stock issued to the project, less stock returned, at average cost.</li>
 * <li>Purchases: posted supplier bills on the project, before VAT, leaving out bill lines for
 * stock items (those went into stock and count when issued).</li>
 * <li>Labour: approved hours at each person's cost rate.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/costing")
public class CostingController {

    static final String MATERIALS_SQL = """
            coalesce((SELECT sum(CASE d.kind WHEN 'ISSUE' THEN d.total_value ELSE -d.total_value END)
                      FROM stock_documents d WHERE d.project_id = p.id AND d.kind IN ('ISSUE', 'RETURN')), 0)""";

    static final String PURCHASES_SQL = """
            coalesce((SELECT sum(round(b.subtotal * b.exchange_rate, 2)
                                 - coalesce((SELECT sum(jl.debit - jl.credit) FROM journal_lines jl
                                             JOIN accounts a ON a.id = jl.account_id
                                             WHERE jl.entry_id = b.journal_entry_id AND a.system_key = 'GRNI'), 0))
                      FROM supplier_bills b WHERE b.project_id = p.id AND b.status = 'POSTED'), 0)""";

    static final String LABOUR_SQL = """
            coalesce((SELECT sum(te.cost) FROM timesheet_entries te
                      WHERE te.project_id = p.id AND te.status = 'APPROVED'), 0)""";

    /** Everything a project has cost so far; used for the cost column on project lists too. */
    static final String COST_SQL = "(" + MATERIALS_SQL + " + " + PURCHASES_SQL + " + " + LABOUR_SQL + ")";

    private final JdbcClient jdbc;

    public CostingController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record BudgetRow(String kind, BigDecimal cost, BigDecimal price) {
    }

    public record Actuals(BigDecimal materials, BigDecimal purchases, BigDecimal labour, BigDecimal total,
            BigDecimal labourHours, BigDecimal pendingHours, BigDecimal pendingLabour, BigDecimal invoiced) {
    }

    public record MaterialRow(UUID itemId, String itemCode, String itemName, String unit, BigDecimal budgetQuantity,
            BigDecimal budgetCost, BigDecimal issued, BigDecimal returned, BigDecimal value) {
    }

    public record LabourRow(UUID staffId, String staffName, BigDecimal hours, BigDecimal billableHours,
            BigDecimal cost, BigDecimal chargeValue) {
    }

    public record Costing(List<BudgetRow> budget, Actuals actuals, List<MaterialRow> materials,
            List<LabourRow> labour) {
    }

    @GetMapping
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public Costing get(@PathVariable UUID projectId) {
        Delivery.project(jdbc, projectId);
        List<BudgetRow> budget = jdbc.sql("""
                SELECT kind, sum(round(quantity * unit_cost, 2)) AS cost, sum(round(quantity * unit_price, 2)) AS price
                FROM project_boq_lines WHERE project_id = :id
                GROUP BY kind
                ORDER BY array_position(ARRAY['MATERIAL', 'LABOUR', 'SUBCONTRACT', 'EQUIPMENT', 'OTHER'], kind)
                """)
                .param("id", projectId)
                .query(BudgetRow.class)
                .list();
        Actuals actuals = jdbc.sql("SELECT " + MATERIALS_SQL + " AS materials, " + PURCHASES_SQL + " AS purchases, "
                + LABOUR_SQL + " AS labour, " + COST_SQL + """
                 AS total,
                       coalesce((SELECT sum(hours) FROM timesheet_entries WHERE project_id = p.id AND status = 'APPROVED'), 0)
                           AS labour_hours,
                       coalesce((SELECT sum(hours) FROM timesheet_entries WHERE project_id = p.id AND status = 'SUBMITTED'), 0)
                           AS pending_hours,
                       coalesce((SELECT sum(cost) FROM timesheet_entries WHERE project_id = p.id AND status = 'SUBMITTED'), 0)
                           AS pending_labour,
                       coalesce((SELECT sum(round(i.subtotal * i.exchange_rate, 2)
                                            * CASE WHEN i.kind = 'CREDIT_NOTE' THEN -1 ELSE 1 END)
                                 FROM sales_invoices i WHERE i.project_id = p.id AND i.status = 'POSTED'), 0) AS invoiced
                FROM projects p WHERE p.id = :id
                """)
                .param("id", projectId)
                .query(Actuals.class)
                .single();
        List<MaterialRow> materials = jdbc.sql("""
                WITH budget AS (
                    SELECT item_id, sum(quantity) AS quantity, sum(round(quantity * unit_cost, 2)) AS cost
                    FROM project_boq_lines WHERE project_id = :id AND item_id IS NOT NULL GROUP BY item_id),
                moved AS (
                    SELECT l.item_id,
                           sum(l.quantity) FILTER (WHERE d.kind = 'ISSUE') AS issued,
                           sum(l.quantity) FILTER (WHERE d.kind = 'RETURN') AS returned,
                           sum(CASE d.kind WHEN 'ISSUE' THEN l.value ELSE -l.value END) AS value
                    FROM stock_document_lines l JOIN stock_documents d ON d.id = l.stock_document_id
                    WHERE d.project_id = :id AND d.kind IN ('ISSUE', 'RETURN') GROUP BY l.item_id)
                SELECT i.id AS item_id, i.code AS item_code, i.name AS item_name, i.unit,
                       b.quantity AS budget_quantity, b.cost AS budget_cost,
                       coalesce(m.issued, 0) AS issued, coalesce(m.returned, 0) AS returned, coalesce(m.value, 0) AS value
                FROM items i
                LEFT JOIN budget b ON b.item_id = i.id
                LEFT JOIN moved m ON m.item_id = i.id
                WHERE b.item_id IS NOT NULL OR m.item_id IS NOT NULL
                ORDER BY i.code
                """)
                .param("id", projectId)
                .query(MaterialRow.class)
                .list();
        List<LabourRow> labour = jdbc.sql("""
                SELECT s.id AS staff_id, s.name AS staff_name, sum(t.hours) AS hours,
                       coalesce(sum(t.hours) FILTER (WHERE t.billable), 0) AS billable_hours, sum(t.cost) AS cost,
                       sum(round(t.hours * t.charge_rate, 2)) FILTER (WHERE t.billable) AS charge_value
                FROM timesheet_entries t JOIN staff s ON s.id = t.staff_id
                WHERE t.project_id = :id AND t.status = 'APPROVED'
                GROUP BY s.id, s.name ORDER BY s.name
                """)
                .param("id", projectId)
                .query(LabourRow.class)
                .list();
        return new Costing(budget, actuals, materials, labour);
    }
}
