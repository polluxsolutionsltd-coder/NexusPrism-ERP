package ke.nexusprism.erp.sales;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.documents.DocumentMath.LineInput;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.projects.ProjectLinks;
import ke.nexusprism.erp.security.AuthenticatedUser;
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

@RestController
@RequestMapping("/api/v1/sales")
public class SalesInvoiceController {

    private final SalesInvoiceService invoices;
    private final ReceiptService receipts;
    private final LegalEntityRepository entities;
    private final JdbcClient jdbc;
    private final AuditService audit;

    public SalesInvoiceController(SalesInvoiceService invoices, ReceiptService receipts,
            LegalEntityRepository entities, JdbcClient jdbc, AuditService audit) {
        this.invoices = invoices;
        this.receipts = receipts;
        this.entities = entities;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    // ---- invoices and credit notes -------------------------------------------------------

    @GetMapping("/invoices")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public List<SalesInvoiceService.Header> list(@RequestParam UUID entityId,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "false") boolean openOnly,
            @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        return jdbc.sql(SalesInvoiceService.HEADER_SQL + """
                 WHERE i.legal_entity_id = :entity
                   AND (CAST(:customer AS uuid) IS NULL OR i.customer_id = :customer)
                   AND (CAST(:status AS text) IS NULL OR i.status = :status)
                   AND (CAST(:businessLine AS uuid) IS NULL OR i.business_line_id = :businessLine)
                   AND (NOT :openOnly OR (i.kind = 'INVOICE' AND i.status = 'POSTED'
                                          AND i.total > i.amount_paid + i.amount_credited))
                 ORDER BY i.invoice_date DESC, i.created_at DESC
                 LIMIT 500
                """)
                .param("entity", entityId)
                .param("customer", customerId)
                .param("status", status)
                .param("openOnly", openOnly)
                .param("businessLine", businessLineId)
                .query(SalesInvoiceService.Header.class)
                .list();
    }

    @GetMapping("/invoices/{id}")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public SalesInvoiceService.Invoice get(@PathVariable UUID id) {
        return invoices.get(id);
    }

    @PostMapping("/invoices")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public SalesInvoiceService.Invoice create(@Valid @RequestBody InvoiceRequest request) {
        UUID id = invoices.createDraft(request.toInput());
        ProjectLinks.assign(jdbc, ProjectLinks.DocumentType.INVOICE, id, request.projectId());
        ke.nexusprism.erp.revenue.ArrangementLinks.assign(jdbc, id, request.revenueArrangementId());
        audit.record(AuthenticatedUser.userId(), "INVOICE_DRAFTED", "sales_invoice", id, Map.of());
        return invoices.get(id);
    }

    @PutMapping("/invoices/{id}")
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public SalesInvoiceService.Invoice update(@PathVariable UUID id, @Valid @RequestBody InvoiceRequest request) {
        invoices.updateDraft(id, request.toInput());
        ProjectLinks.assign(jdbc, ProjectLinks.DocumentType.INVOICE, id, request.projectId());
        ke.nexusprism.erp.revenue.ArrangementLinks.assign(jdbc, id, request.revenueArrangementId());
        return invoices.get(id);
    }

    @PostMapping("/invoices/{id}/post")
    @PreAuthorize("hasAuthority('sales.post')")
    @Transactional
    public SalesInvoiceService.Invoice post(@PathVariable UUID id) {
        invoices.post(id);
        return invoices.get(id);
    }

    @PostMapping("/invoices/{id}/cancel")
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public SalesInvoiceService.Invoice cancel(@PathVariable UUID id) {
        invoices.cancelDraft(id);
        return invoices.get(id);
    }

    @PostMapping("/invoices/{id}/credit-note")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sales.post')")
    @Transactional
    public SalesInvoiceService.Invoice creditNote(@PathVariable UUID id, @RequestBody CreditNoteRequest request) {
        return invoices.get(invoices.creditNote(id, request.date(), request.reason(), request.lines()));
    }

    // ---- receipts ------------------------------------------------------------------------

    @GetMapping("/receipts")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public List<ReceiptService.ReceiptView> receipts(@RequestParam UUID entityId,
            @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        return receipts.list(entityId, businessLineId);
    }

    @GetMapping("/receipts/{id}")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public ReceiptService.Receipt receipt(@PathVariable UUID id) {
        return receipts.get(id);
    }

    @PostMapping("/receipts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sales.post')")
    @Transactional
    public ReceiptService.Receipt recordReceipt(@Valid @RequestBody ReceiptRequest request) {
        return receipts.get(receipts.record(new ReceiptService.ReceiptInput(request.entityId(), request.customerId(),
                request.receiptDate(), request.currency(), request.exchangeRate(), request.method(),
                request.reference(), request.bankAccountId(), request.amount(), request.withheldVat(),
                request.withheldTax(), request.businessLineId(), request.allocations())));
    }

    // ---- receivables ageing ----------------------------------------------------------------

    /** Open invoice balances in base currency, bucketed by days past due. */
    @GetMapping("/reports/ar-aging")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public List<AgingRow> aging(@RequestParam UUID entityId, @RequestParam(required = false) LocalDate asOf,
            @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        return agingRows(jdbc, "sales_invoices", "customer_id", "customers", "invoice_date",
                "AND d.kind = 'INVOICE'", entityId, asOf, businessLineId);
    }

    /** Shared by receivables and payables ageing. Balances are converted at each document's rate. */
    public static List<AgingRow> agingRows(JdbcClient jdbc, String table, String partyColumn, String partyTable,
            String dateColumn, String extraFilter, UUID entityId, LocalDate asOf, UUID businessLineId) {
        return jdbc.sql("""
                WITH open_docs AS (
                    SELECT d.%2$s AS party_id,
                           round((d.total - d.amount_paid - d.amount_credited) * d.exchange_rate, 2) AS balance,
                           :asOf - d.due_date AS days_overdue
                    FROM %1$s d
                    WHERE d.legal_entity_id = :entity AND d.status = 'POSTED' AND d.%4$s <= :asOf %5$s
                      AND d.total > d.amount_paid + d.amount_credited
                      AND (CAST(:businessLine AS uuid) IS NULL OR d.business_line_id = :businessLine)
                )
                SELECT p.id AS party_id, p.name AS party_name,
                       sum(balance) FILTER (WHERE days_overdue <= 0) AS current_amount,
                       sum(balance) FILTER (WHERE days_overdue BETWEEN 1 AND 30) AS days_1_to_30,
                       sum(balance) FILTER (WHERE days_overdue BETWEEN 31 AND 60) AS days_31_to_60,
                       sum(balance) FILTER (WHERE days_overdue BETWEEN 61 AND 90) AS days_61_to_90,
                       sum(balance) FILTER (WHERE days_overdue > 90) AS over_90,
                       sum(balance) AS total
                FROM open_docs o JOIN %3$s p ON p.id = o.party_id
                GROUP BY p.id, p.name
                ORDER BY total DESC
                """.formatted(table, partyColumn, partyTable, dateColumn, extraFilter))
                .param("entity", entityId)
                .param("asOf", asOf != null ? asOf : LocalDate.now())
                .param("businessLine", businessLineId)
                .query((rs, n) -> new AgingRow(rs.getObject("party_id", UUID.class), rs.getString("party_name"),
                        nz(rs.getBigDecimal("current_amount")), nz(rs.getBigDecimal("days_1_to_30")),
                        nz(rs.getBigDecimal("days_31_to_60")), nz(rs.getBigDecimal("days_61_to_90")),
                        nz(rs.getBigDecimal("over_90")), nz(rs.getBigDecimal("total"))))
                .list();
    }

    private static BigDecimal nz(BigDecimal v) {
        return SalesInvoiceService.zeroIfNull(v);
    }

    // ---- requests --------------------------------------------------------------------------

    public record InvoiceRequest(@NotNull UUID entityId, @NotNull UUID customerId, LocalDate invoiceDate,
            LocalDate dueDate, String currency, BigDecimal exchangeRate, String reference, String notes,
            UUID businessLineId, @NotEmpty List<LineInput> lines, UUID projectId, UUID revenueArrangementId) {

        SalesInvoiceService.InvoiceInput toInput() {
            return new SalesInvoiceService.InvoiceInput(entityId, customerId, invoiceDate, dueDate, currency,
                    exchangeRate, reference, notes, businessLineId, lines);
        }
    }

    public record CreditNoteRequest(LocalDate date, String reason, List<LineInput> lines) {
    }

    public record ReceiptRequest(@NotNull UUID entityId, @NotNull UUID customerId, LocalDate receiptDate,
            String currency, BigDecimal exchangeRate, String method, String reference, @NotNull UUID bankAccountId,
            @NotNull BigDecimal amount, BigDecimal withheldVat, BigDecimal withheldTax, UUID businessLineId,
            @NotEmpty List<ReceiptService.Allocation> allocations) {
    }

    public record AgingRow(UUID partyId, String partyName, BigDecimal current, BigDecimal days1To30,
            BigDecimal days31To60, BigDecimal days61To90, BigDecimal over90, BigDecimal total) {
    }
}
