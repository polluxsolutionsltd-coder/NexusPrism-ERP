package ke.nexusprism.erp.intercompany;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Group company links, matching bills, and the intercompany reconciliation. */
@RestController
@RequestMapping("/api/v1/intercompany")
public class IntercompanyController {

    private final IntercompanyService service;
    private final JdbcClient jdbc;

    public IntercompanyController(IntercompanyService service, JdbcClient jdbc) {
        this.service = service;
        this.jdbc = jdbc;
    }

    public record Company(UUID entityId, String code, String name, String baseCurrency, UUID customerId,
            String customerCode, UUID supplierId, String supplierCode) {
    }

    @GetMapping("/companies")
    @PreAuthorize("hasAuthority('sales.read') or hasAuthority('purchasing.read') or hasAuthority('accounting.read')")
    @Transactional(readOnly = true)
    public List<Company> companies() {
        return jdbc.sql("""
                SELECT e.id AS entity_id, e.code, e.name, e.base_currency, c.id AS customer_id, c.code AS customer_code,
                       s.id AS supplier_id, s.code AS supplier_code
                FROM legal_entities e
                LEFT JOIN customers c ON c.internal_entity_id = e.id
                LEFT JOIN suppliers s ON s.internal_entity_id = e.id
                WHERE e.is_active
                ORDER BY e.code
                """)
                .query(Company.class)
                .list();
    }

    @PostMapping("/setup")
    @PreAuthorize("hasAuthority('sales.manage') and hasAuthority('purchasing.manage')")
    @Transactional
    public IntercompanyService.SetupResult setup() {
        return service.setup();
    }

    @PostMapping("/invoices/{invoiceId}/bill")
    @PreAuthorize("hasAuthority('purchasing.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, UUID> createBill(@PathVariable UUID invoiceId) {
        return Map.of("billId", service.createMatchingBill(invoiceId));
    }

    // ------------------------------------------------------------------------------------
    // Reconciliation
    // ------------------------------------------------------------------------------------

    /** What one company says another owes it, against what that company says it owes. */
    public record Balance(UUID sellerId, String sellerName, UUID buyerId, String buyerName, String currency,
            BigDecimal receivable, BigDecimal payable, BigDecimal difference) {
    }

    /** A group invoice or bill that is not yet matched on both sides. */
    public record Item(String issue, UUID sellerId, String sellerName, UUID buyerId, String buyerName,
            UUID invoiceId, String invoiceNumber, UUID billId, String billNumber, LocalDate documentDate,
            String currency, BigDecimal invoiceBalance, BigDecimal billBalance) {
    }

    public record Reconciliation(List<Balance> balances, List<Item> items) {
    }

    @GetMapping("/reconciliation")
    @PreAuthorize("hasAuthority('accounting.read')")
    @Transactional(readOnly = true)
    public Reconciliation reconciliation() {
        // Balances are in document currency, so companies with different base currencies still
        // compare like with like.
        List<Balance> balances = jdbc.sql("""
                WITH receivable AS (
                    SELECT i.legal_entity_id AS seller_id, c.internal_entity_id AS buyer_id, i.currency,
                           sum(i.total - i.amount_paid - i.amount_credited) AS amount
                    FROM sales_invoices i JOIN customers c ON c.id = i.customer_id
                    WHERE c.internal_entity_id IS NOT NULL AND i.status = 'POSTED' AND i.kind = 'INVOICE'
                    GROUP BY 1, 2, 3
                ), payable AS (
                    SELECT s.internal_entity_id AS seller_id, b.legal_entity_id AS buyer_id, b.currency,
                           sum(b.total - b.amount_paid - b.amount_credited) AS amount
                    FROM supplier_bills b JOIN suppliers s ON s.id = b.supplier_id
                    WHERE s.internal_entity_id IS NOT NULL AND b.status = 'POSTED'
                    GROUP BY 1, 2, 3
                )
                SELECT x.seller_id, se.name AS seller_name, x.buyer_id, be.name AS buyer_name, x.currency,
                       coalesce(r.amount, 0) AS receivable, coalesce(p.amount, 0) AS payable,
                       coalesce(r.amount, 0) - coalesce(p.amount, 0) AS difference
                FROM (SELECT seller_id, buyer_id, currency FROM receivable
                      UNION SELECT seller_id, buyer_id, currency FROM payable) x
                LEFT JOIN receivable r USING (seller_id, buyer_id, currency)
                LEFT JOIN payable p USING (seller_id, buyer_id, currency)
                JOIN legal_entities se ON se.id = x.seller_id
                JOIN legal_entities be ON be.id = x.buyer_id
                ORDER BY se.code, be.code, x.currency
                """)
                .query(Balance.class)
                .list();

        List<Item> items = jdbc.sql("""
                SELECT * FROM (
                    SELECT CASE
                               WHEN b.id IS NULL THEN 'NO_BILL'
                               WHEN b.status = 'DRAFT' THEN 'BILL_NOT_POSTED'
                               WHEN i.total - i.amount_paid - i.amount_credited
                                    <> b.total - b.amount_paid - b.amount_credited THEN 'BALANCE_DIFFERS'
                           END AS issue,
                           i.legal_entity_id AS seller_id, se.name AS seller_name,
                           c.internal_entity_id AS buyer_id, be.name AS buyer_name,
                           i.id AS invoice_id, i.number AS invoice_number, b.id AS bill_id, b.number AS bill_number,
                           i.invoice_date AS document_date, i.currency,
                           i.total - i.amount_paid - i.amount_credited AS invoice_balance,
                           CASE WHEN b.status = 'POSTED' THEN b.total - b.amount_paid - b.amount_credited END AS bill_balance
                    FROM sales_invoices i
                    JOIN customers c ON c.id = i.customer_id
                    JOIN legal_entities se ON se.id = i.legal_entity_id
                    JOIN legal_entities be ON be.id = c.internal_entity_id
                    LEFT JOIN supplier_bills b ON b.source_invoice_id = i.id AND b.status <> 'CANCELLED'
                    WHERE c.internal_entity_id IS NOT NULL AND i.status = 'POSTED' AND i.kind = 'INVOICE'
                    UNION ALL
                    SELECT 'BILL_WITHOUT_INVOICE', s.internal_entity_id, se.name, b.legal_entity_id, be.name,
                           NULL, NULL, b.id, b.number, b.bill_date, b.currency, NULL,
                           b.total - b.amount_paid - b.amount_credited
                    FROM supplier_bills b
                    JOIN suppliers s ON s.id = b.supplier_id
                    JOIN legal_entities se ON se.id = s.internal_entity_id
                    JOIN legal_entities be ON be.id = b.legal_entity_id
                    WHERE s.internal_entity_id IS NOT NULL AND b.status = 'POSTED' AND b.source_invoice_id IS NULL
                ) q
                WHERE issue IS NOT NULL
                ORDER BY document_date, invoice_number NULLS LAST, bill_number
                """)
                .query(Item.class)
                .list();
        return new Reconciliation(balances, items);
    }
}
