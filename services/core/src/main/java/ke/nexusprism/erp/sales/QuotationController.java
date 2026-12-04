package ke.nexusprism.erp.sales;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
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
import ke.nexusprism.erp.countries.CountryPacks;
import ke.nexusprism.erp.documents.DocumentMath;
import ke.nexusprism.erp.documents.DocumentMath.LineInput;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.projects.ProjectLinks;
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
 * Quotations. A quotation can be edited while DRAFT or SENT, marked ACCEPTED or DECLINED,
 * and turned into a draft invoice, after which it is INVOICED.
 */
@RestController
@RequestMapping("/api/v1/sales/quotations")
public class QuotationController {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final SequenceService sequences;
    private final SalesInvoiceService invoices;
    private final AuditService audit;

    public QuotationController(JdbcClient jdbc, LegalEntityRepository entities, SequenceService sequences,
            SalesInvoiceService invoices, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.sequences = sequences;
        this.invoices = invoices;
        this.audit = audit;
    }

    private static final String HEADER_SQL = """
            SELECT q.id, q.legal_entity_id, q.number, q.customer_id, c.name AS customer_name, q.quote_date,
                   q.valid_until, q.currency, q.exchange_rate, q.status, q.reference, q.notes, q.subtotal,
                   q.tax_total, q.total, q.business_line_id, b.name AS business_line_name,
                   (SELECT i.id FROM sales_invoices i WHERE i.quotation_id = q.id AND i.status <> 'CANCELLED'
                    ORDER BY i.created_at DESC LIMIT 1) AS invoice_id,
                   q.created_at, q.project_id, pj.number AS project_number, pj.name AS project_name
            FROM quotations q JOIN customers c ON c.id = q.customer_id
            LEFT JOIN business_lines b ON b.id = q.business_line_id
            LEFT JOIN projects pj ON pj.id = q.project_id
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public List<Header> list(@RequestParam UUID entityId, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        return jdbc.sql(HEADER_SQL + """
                 WHERE q.legal_entity_id = :entity AND (CAST(:status AS text) IS NULL OR q.status = :status)
                   AND (CAST(:businessLine AS uuid) IS NULL OR q.business_line_id = :businessLine)
                 ORDER BY q.quote_date DESC, q.number DESC LIMIT 500
                """)
                .param("entity", entityId)
                .param("status", status)
                .param("businessLine", businessLineId)
                .query(Header.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('sales.read')")
    @Transactional(readOnly = true)
    public Quotation get(@PathVariable UUID id) {
        Header header = jdbc.sql(HEADER_SQL + " WHERE q.id = :id")
                .param("id", id)
                .query(Header.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Quotation not found"));
        List<Line> lines = jdbc.sql("""
                SELECT line_no, item_code, description, quantity, unit_price, discount_percent, tax_code,
                       business_line_id, net_amount, tax_amount
                FROM quotation_lines WHERE quotation_id = :id ORDER BY line_no
                """)
                .param("id", id)
                .query(Line.class)
                .list();
        return new Quotation(header, lines);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public Quotation create(@Valid @RequestBody QuotationRequest request) {
        var entity = entities.require(request.entityId());
        var customer = CustomerController.find(jdbc, request.customerId());
        LocalDate date = request.quoteDate() != null ? request.quoteDate() : LocalDate.now();
        String currency = currency(request.currency(), customer.currency());
        BigDecimal rate = DocumentMath.exchangeRate(currency, entity.baseCurrency(), request.exchangeRate());
        UUID businessLine = BusinessLines.requireActive(jdbc, request.businessLineId());
        var totals = DocumentMath.calculate(CountryPacks.of(entity.countryCode()), DocumentMath.withBusinessLine(request.lines(), businessLine));
        UUID id = UUID.randomUUID();
        String number = sequences.next(entity.id(), "QUO");
        jdbc.sql("""
                INSERT INTO quotations (id, tenant_id, legal_entity_id, number, customer_id, quote_date, valid_until,
                    currency, exchange_rate, reference, notes, subtotal, tax_total, total, created_by, business_line_id)
                VALUES (:id, :tenant, :entity, :number, :customer, :date, :valid, :currency, :rate, :reference,
                    :notes, :subtotal, :tax, :total, :user, :businessLine)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", entity.id())
                .param("number", number)
                .param("customer", customer.id())
                .param("date", date)
                .param("valid", request.validUntil() != null ? request.validUntil() : date.plusDays(30))
                .param("currency", currency)
                .param("rate", rate)
                .param("reference", request.reference())
                .param("notes", request.notes())
                .param("subtotal", totals.subtotal())
                .param("tax", totals.taxTotal())
                .param("total", totals.total())
                .param("user", AuthenticatedUser.userIdOrNull())
                .param("businessLine", businessLine)
                .update();
        insertLines(id, totals);
        ProjectLinks.assign(jdbc, ProjectLinks.DocumentType.QUOTATION, id, request.projectId());
        audit.record(AuthenticatedUser.userId(), "QUOTATION_CREATED", "quotation", id,
                Map.of("number", number, "total", totals.total().toPlainString()));
        return get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public Quotation update(@PathVariable UUID id, @Valid @RequestBody QuotationRequest request) {
        var current = get(id).header();
        if (!current.status().equals("DRAFT") && !current.status().equals("SENT")) {
            throw new ApiException(HttpStatus.CONFLICT, "Quotation " + current.number() + " is "
                    + current.status().toLowerCase() + " and can no longer be edited");
        }
        var entity = entities.require(current.legalEntityId());
        var customer = CustomerController.find(jdbc, request.customerId());
        String currency = currency(request.currency(), customer.currency());
        BigDecimal rate = DocumentMath.exchangeRate(currency, entity.baseCurrency(), request.exchangeRate());
        UUID businessLine = BusinessLines.requireActive(jdbc, request.businessLineId());
        var totals = DocumentMath.calculate(CountryPacks.of(entity.countryCode()), DocumentMath.withBusinessLine(request.lines(), businessLine));
        LocalDate date = request.quoteDate() != null ? request.quoteDate() : current.quoteDate();
        jdbc.sql("""
                UPDATE quotations SET customer_id = :customer, quote_date = :date, valid_until = :valid,
                       currency = :currency, exchange_rate = :rate, reference = :reference, notes = :notes,
                       subtotal = :subtotal, tax_total = :tax, total = :total, business_line_id = :businessLine
                WHERE id = :id
                """)
                .param("id", id)
                .param("customer", customer.id())
                .param("date", date)
                .param("valid", request.validUntil() != null ? request.validUntil() : current.validUntil())
                .param("currency", currency)
                .param("rate", rate)
                .param("reference", request.reference())
                .param("notes", request.notes())
                .param("subtotal", totals.subtotal())
                .param("tax", totals.taxTotal())
                .param("total", totals.total())
                .param("businessLine", businessLine)
                .update();
        jdbc.sql("DELETE FROM quotation_lines WHERE quotation_id = :id").param("id", id).update();
        insertLines(id, totals);
        ProjectLinks.assign(jdbc, ProjectLinks.DocumentType.QUOTATION, id, request.projectId());
        return get(id);
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public Quotation setStatus(@PathVariable UUID id, @Valid @RequestBody StatusChange request) {
        var current = get(id).header();
        if (current.status().equals("INVOICED")) {
            throw new ApiException(HttpStatus.CONFLICT, "Quotation " + current.number() + " has been invoiced");
        }
        jdbc.sql("UPDATE quotations SET status = :status WHERE id = :id")
                .param("status", request.status())
                .param("id", id)
                .update();
        audit.record(AuthenticatedUser.userId(), "QUOTATION_" + request.status(), "quotation", id,
                Map.of("number", current.number()));
        return get(id);
    }

    /** Creates a draft invoice from the quotation, dated today. */
    @PostMapping("/{id}/invoice")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public SalesInvoiceService.Invoice toInvoice(@PathVariable UUID id) {
        var quotation = get(id);
        var h = quotation.header();
        if (h.status().equals("INVOICED") || h.status().equals("DECLINED")) {
            throw new ApiException(HttpStatus.CONFLICT, "Quotation " + h.number() + " is " + h.status().toLowerCase());
        }
        if (h.invoiceId() != null) {
            throw new ApiException(HttpStatus.CONFLICT, "Quotation " + h.number() + " already has a draft invoice");
        }
        List<LineInput> lines = quotation.lines().stream()
                .map(l -> new LineInput(l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                        l.discountPercent(), l.taxCode(), l.businessLineId(), null))
                .toList();
        UUID invoiceId = invoices.createDraft(new SalesInvoiceService.InvoiceInput(h.legalEntityId(), h.customerId(),
                LocalDate.now(), null, h.currency(), h.exchangeRate(), h.reference(), h.notes(), h.businessLineId(),
                lines),
                "INVOICE", null, id);
        jdbc.sql("UPDATE quotations SET status = 'ACCEPTED' WHERE id = :id AND status <> 'ACCEPTED'")
                .param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "QUOTATION_TO_INVOICE", "quotation", id,
                Map.of("number", h.number(), "invoiceId", invoiceId));
        return invoices.get(invoiceId);
    }

    private void insertLines(UUID quotationId, DocumentMath.Totals totals) {
        for (var l : totals.lines()) {
            jdbc.sql("""
                    INSERT INTO quotation_lines (tenant_id, quotation_id, line_no, item_code, description, quantity,
                        unit_price, discount_percent, tax_code, business_line_id, net_amount, tax_amount)
                    VALUES (:tenant, :quotation, :lineNo, :item, :description, :quantity, :price, :discount, :tax,
                        :businessLine, :net, :vat)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("quotation", quotationId)
                    .param("lineNo", l.lineNo())
                    .param("item", l.itemCode())
                    .param("description", l.description())
                    .param("quantity", l.quantity())
                    .param("price", l.unitPrice())
                    .param("discount", l.discountPercent())
                    .param("tax", l.taxCode().name())
                    .param("businessLine", l.businessLineId())
                    .param("net", l.netAmount())
                    .param("vat", l.taxAmount())
                    .update();
        }
    }

    private static String currency(String requested, String customerDefault) {
        return requested == null || requested.isBlank() ? customerDefault : requested.toUpperCase();
    }

    public record QuotationRequest(@NotNull UUID entityId, @NotNull UUID customerId, LocalDate quoteDate,
            LocalDate validUntil, String currency, BigDecimal exchangeRate, String reference, String notes,
            UUID businessLineId, @NotEmpty List<LineInput> lines, UUID projectId) {
    }

    public record StatusChange(@NotNull @Pattern(regexp = "DRAFT|SENT|ACCEPTED|DECLINED") String status) {
    }

    public record Header(UUID id, UUID legalEntityId, String number, UUID customerId, String customerName,
            LocalDate quoteDate, LocalDate validUntil, String currency, BigDecimal exchangeRate, String status,
            String reference, String notes, BigDecimal subtotal, BigDecimal taxTotal, BigDecimal total,
            UUID businessLineId, String businessLineName, UUID invoiceId, OffsetDateTime createdAt,
            UUID projectId, String projectNumber, String projectName) {
    }

    public record Line(int lineNo, String itemCode, String description, BigDecimal quantity, BigDecimal unitPrice,
            BigDecimal discountPercent, String taxCode, UUID businessLineId, BigDecimal netAmount,
            BigDecimal taxAmount) {
    }

    public record Quotation(Header header, List<Line> lines) {
    }
}
