package ke.nexusprism.erp.revenue;

import java.util.UUID;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Ties a draft sales invoice to the revenue arrangement it bills, or unties it. */
public final class ArrangementLinks {

    private ArrangementLinks() {
    }

    private record Draft(UUID legalEntityId, UUID customerId, String currency, String status, String kind,
            String baseCurrency) {
    }

    private record Arrangement(UUID legalEntityId, UUID customerId, String number, String status) {
    }

    public static void assign(JdbcClient jdbc, UUID invoiceId, UUID arrangementId) {
        Draft inv = jdbc.sql("""
                SELECT i.legal_entity_id, i.customer_id, i.currency, i.status, i.kind, e.base_currency
                FROM sales_invoices i JOIN legal_entities e ON e.id = i.legal_entity_id WHERE i.id = :id
                """).param("id", invoiceId).query(Draft.class).single();
        if (arrangementId != null) {
            Arrangement a = jdbc.sql("""
                    SELECT legal_entity_id, customer_id, number, status FROM revenue_arrangements WHERE id = :id
                    """).param("id", arrangementId).query(Arrangement.class).optional()
                    .orElseThrow(() -> unprocessable("That revenue arrangement was not found"));
            if (!a.legalEntityId().equals(inv.legalEntityId()) || !a.customerId().equals(inv.customerId())) {
                throw unprocessable(a.number() + " is for another customer or company");
            }
            if (a.status().equals("CANCELLED")) {
                throw unprocessable(a.number() + " has been cancelled");
            }
            if (!inv.currency().equals(inv.baseCurrency())) {
                throw unprocessable("An invoice for a revenue arrangement must be in " + inv.baseCurrency());
            }
        }
        jdbc.sql("UPDATE sales_invoices SET revenue_arrangement_id = :a WHERE id = :id AND status = 'DRAFT'")
                .param("a", arrangementId).param("id", invoiceId).update();
    }

    private static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
