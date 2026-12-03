package ke.nexusprism.erp.projects;

import java.util.UUID;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Puts quotations, invoices, purchase orders and bills on a project, or takes them off. */
public final class ProjectLinks {

    private ProjectLinks() {
    }

    /** The kinds of document a project can hold, and the table each lives in. */
    public enum DocumentType {
        QUOTATION("quotations", "Quotation"),
        INVOICE("sales_invoices", "Invoice"),
        PURCHASE_ORDER("purchase_orders", "Purchase order"),
        BILL("supplier_bills", "Bill");

        final String table;
        final String label;

        DocumentType(String table, String label) {
            this.table = table;
            this.label = label;
        }
    }

    /**
     * Checks that the project exists in the document's company and is still open to new
     * documents; null stays null.
     */
    public static UUID requireOpen(JdbcClient jdbc, UUID entityId, UUID projectId) {
        if (projectId == null) {
            return null;
        }
        var row = jdbc.sql("SELECT legal_entity_id, number, status FROM projects WHERE id = :id")
                .param("id", projectId)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)})
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Project not found"));
        if (!row[0].equals(entityId)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Project " + row[1] + " belongs to another company");
        }
        if (row[2].equals("STOPPED")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Project " + row[1] + " has been stopped");
        }
        return projectId;
    }

    /** Sets the document's project, checking it belongs to the same company. */
    public static void assign(JdbcClient jdbc, DocumentType type, UUID documentId, UUID projectId) {
        var current = jdbc.sql("SELECT legal_entity_id, project_id FROM " + type.table + " WHERE id = :id")
                .param("id", documentId)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)})
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, type.label + " not found"));
        if (java.util.Objects.equals(current[1], projectId)) {
            return;
        }
        requireOpen(jdbc, current[0], projectId);
        jdbc.sql("UPDATE " + type.table + " SET project_id = :project WHERE id = :id")
                .param("project", projectId)
                .param("id", documentId)
                .update();
    }

    /** Takes a document off a project, if it is on it. */
    public static int unassign(JdbcClient jdbc, DocumentType type, UUID documentId, UUID projectId) {
        return jdbc.sql("UPDATE " + type.table + " SET project_id = NULL WHERE id = :id AND project_id = :project")
                .param("id", documentId)
                .param("project", projectId)
                .update();
    }
}
