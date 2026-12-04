package ke.nexusprism.erp.purchasing;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.accounting.AccountRepository;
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
 * Purchase orders. A draft is edited until someone with {@code purchasing.approve}
 * approves it. Approved orders are billed (one or more bills), and close automatically
 * once bills cover their total, or can be closed or cancelled by hand.
 */
@RestController
@RequestMapping("/api/v1/purchasing/orders")
public class PurchaseOrderController {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AccountRepository accounts;
    private final SequenceService sequences;
    private final SupplierBillService bills;
    private final AuditService audit;

    public PurchaseOrderController(JdbcClient jdbc, LegalEntityRepository entities, AccountRepository accounts,
            SequenceService sequences, SupplierBillService bills, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.accounts = accounts;
        this.sequences = sequences;
        this.bills = bills;
        this.audit = audit;
    }

    private static final String HEADER_SQL = """
            SELECT po.id, po.legal_entity_id, po.number, po.supplier_id, s.name AS supplier_name, po.order_date,
                   po.expected_date, po.currency, po.exchange_rate, po.status, po.reference, po.notes, po.subtotal,
                   po.tax_total, po.total, po.business_line_id, bl.name AS business_line_name,
                   (SELECT coalesce(sum(b.total), 0) FROM supplier_bills b
                    WHERE b.purchase_order_id = po.id AND b.status = 'POSTED') AS billed,
                   u.full_name AS approved_by_name, po.approved_at, po.created_at,
                   po.project_id, pj.number AS project_number, pj.name AS project_name
            FROM purchase_orders po
            LEFT JOIN projects pj ON pj.id = po.project_id
            JOIN suppliers s ON s.id = po.supplier_id
            LEFT JOIN users u ON u.id = po.approved_by
            LEFT JOIN business_lines bl ON bl.id = po.business_line_id
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('purchasing.read')")
    @Transactional(readOnly = true)
    public List<Header> list(@RequestParam UUID entityId, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        return jdbc.sql(HEADER_SQL + """
                 WHERE po.legal_entity_id = :entity AND (CAST(:status AS text) IS NULL OR po.status = :status)
                   AND (CAST(:businessLine AS uuid) IS NULL OR po.business_line_id = :businessLine)
                 ORDER BY po.order_date DESC, po.number DESC LIMIT 500
                """)
                .param("entity", entityId)
                .param("status", status)
                .param("businessLine", businessLineId)
                .query(Header.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('purchasing.read')")
    @Transactional(readOnly = true)
    public PurchaseOrder get(@PathVariable UUID id) {
        Header header = jdbc.sql(HEADER_SQL + " WHERE po.id = :id")
                .param("id", id)
                .query(Header.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Purchase order not found"));
        List<SupplierBillService.LineView> lines = jdbc.sql("""
                SELECT line_no, item_code, description, quantity, unit_price, discount_percent, tax_code,
                       business_line_id, expense_account_id, net_amount, tax_amount
                FROM purchase_order_lines WHERE purchase_order_id = :id ORDER BY line_no
                """)
                .param("id", id)
                .query(SupplierBillService.LineView.class)
                .list();
        return new PurchaseOrder(header, lines);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('purchasing.manage')")
    @Transactional
    public PurchaseOrder create(@Valid @RequestBody OrderRequest request) {
        var entity = entities.require(request.entityId());
        var supplier = SupplierController.find(jdbc, request.supplierId());
        if (!supplier.isActive()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Supplier " + supplier.code() + " is inactive");
        }
        String currency = currency(request.currency(), supplier.currency());
        BigDecimal rate = DocumentMath.exchangeRate(currency, entity.baseCurrency(), request.exchangeRate());
        UUID businessLine = BusinessLines.requireActive(jdbc, request.businessLineId());
        var totals = DocumentMath.calculate(CountryPacks.of(entity.countryCode()), DocumentMath.withBusinessLine(request.lines(), businessLine));
        SupplierBillService.checkAccounts(accounts, entity.id(), totals);
        UUID id = UUID.randomUUID();
        String number = sequences.next(entity.id(), "PO");
        jdbc.sql("""
                INSERT INTO purchase_orders (id, tenant_id, legal_entity_id, number, supplier_id, order_date,
                    expected_date, currency, exchange_rate, reference, notes, subtotal, tax_total, total, created_by,
                    business_line_id)
                VALUES (:id, :tenant, :entity, :number, :supplier, :date, :expected, :currency, :rate, :reference,
                    :notes, :subtotal, :tax, :total, :user, :businessLine)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", entity.id())
                .param("number", number)
                .param("supplier", supplier.id())
                .param("date", request.orderDate() != null ? request.orderDate() : LocalDate.now())
                .param("expected", request.expectedDate())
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
        insertLines(id, entity.id(), totals);
        ProjectLinks.assign(jdbc, ProjectLinks.DocumentType.PURCHASE_ORDER, id, request.projectId());
        audit.record(AuthenticatedUser.userId(), "PO_CREATED", "purchase_order", id,
                Map.of("number", number, "total", totals.total().toPlainString()));
        return get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('purchasing.manage')")
    @Transactional
    public PurchaseOrder update(@PathVariable UUID id, @Valid @RequestBody OrderRequest request) {
        var current = lockDraft(id);
        var entity = entities.require(current.legalEntityId());
        var supplier = SupplierController.find(jdbc, request.supplierId());
        String currency = currency(request.currency(), supplier.currency());
        BigDecimal rate = DocumentMath.exchangeRate(currency, entity.baseCurrency(), request.exchangeRate());
        UUID businessLine = BusinessLines.requireActive(jdbc, request.businessLineId());
        var totals = DocumentMath.calculate(CountryPacks.of(entity.countryCode()), DocumentMath.withBusinessLine(request.lines(), businessLine));
        SupplierBillService.checkAccounts(accounts, entity.id(), totals);
        jdbc.sql("""
                UPDATE purchase_orders SET supplier_id = :supplier, order_date = :date, expected_date = :expected,
                       currency = :currency, exchange_rate = :rate, reference = :reference, notes = :notes,
                       subtotal = :subtotal, tax_total = :tax, total = :total, business_line_id = :businessLine
                WHERE id = :id
                """)
                .param("id", id)
                .param("businessLine", businessLine)
                .param("supplier", supplier.id())
                .param("date", request.orderDate() != null ? request.orderDate() : current.orderDate())
                .param("expected", request.expectedDate())
                .param("currency", currency)
                .param("rate", rate)
                .param("reference", request.reference())
                .param("notes", request.notes())
                .param("subtotal", totals.subtotal())
                .param("tax", totals.taxTotal())
                .param("total", totals.total())
                .update();
        jdbc.sql("DELETE FROM purchase_order_lines WHERE purchase_order_id = :id").param("id", id).update();
        insertLines(id, entity.id(), totals);
        ProjectLinks.assign(jdbc, ProjectLinks.DocumentType.PURCHASE_ORDER, id, request.projectId());
        return get(id);
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAuthority('purchasing.approve')")
    @Transactional
    public PurchaseOrder approve(@PathVariable UUID id) {
        var current = lockDraft(id);
        jdbc.sql("UPDATE purchase_orders SET status = 'APPROVED', approved_by = :user, approved_at = now() WHERE id = :id")
                .param("user", AuthenticatedUser.userId())
                .param("id", id)
                .update();
        audit.record(AuthenticatedUser.userId(), "PO_APPROVED", "purchase_order", id,
                Map.of("number", current.number(), "total", current.total().toPlainString()));
        return get(id);
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAuthority('purchasing.manage')")
    @Transactional
    public PurchaseOrder setStatus(@PathVariable UUID id, @Valid @RequestBody StatusChange request) {
        var current = get(id).header();
        String to = request.status();
        boolean allowed = switch (to) {
            case "CANCELLED" -> current.status().equals("DRAFT")
                    || (current.status().equals("APPROVED") && current.billed().signum() == 0);
            case "CLOSED" -> current.status().equals("APPROVED");
            default -> false;
        };
        if (!allowed) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Purchase order " + current.number() + " is " + current.status().toLowerCase() + " and cannot be "
                            + (to.equals("CLOSED") ? "closed" : "cancelled"));
        }
        jdbc.sql("UPDATE purchase_orders SET status = :status WHERE id = :id").param("status", to).param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "PO_" + to, "purchase_order", id, Map.of("number", current.number()));
        return get(id);
    }

    /** Creates a draft bill for what is still unbilled on an approved order. */
    @PostMapping("/{id}/bill")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('purchasing.manage')")
    @Transactional
    public SupplierBillService.Bill toBill(@PathVariable UUID id, @Valid @RequestBody BillFromOrder request) {
        var order = get(id);
        var h = order.header();
        if (!h.status().equals("APPROVED")) {
            throw new ApiException(HttpStatus.CONFLICT, "Only approved purchase orders can be billed; "
                    + h.number() + " is " + h.status().toLowerCase());
        }
        List<LineInput> lines = order.lines().stream()
                .map(l -> new LineInput(l.itemCode(), l.description(), l.quantity(), l.unitPrice(),
                        l.discountPercent(), l.taxCode(), l.businessLineId(), l.expenseAccountId()))
                .toList();
        UUID billId = bills.createDraft(new SupplierBillService.BillInput(h.legalEntityId(), h.supplierId(),
                request.supplierInvoiceNumber(), request.billDate(), null, h.currency(), h.exchangeRate(), id,
                h.reference(), h.businessLineId(), lines));
        return bills.get(billId);
    }

    private Header lockDraft(UUID id) {
        jdbc.sql("SELECT 1 FROM purchase_orders WHERE id = :id FOR UPDATE").param("id", id).query(Integer.class).optional();
        var current = get(id).header();
        if (!current.status().equals("DRAFT")) {
            throw new ApiException(HttpStatus.CONFLICT, "Purchase order " + current.number() + " is "
                    + current.status().toLowerCase());
        }
        return current;
    }

    private void insertLines(UUID orderId, UUID entityId, DocumentMath.Totals totals) {
        for (var l : totals.lines()) {
            jdbc.sql("""
                    INSERT INTO purchase_order_lines (tenant_id, legal_entity_id, purchase_order_id, line_no, item_code,
                        description, quantity, unit_price, discount_percent, tax_code, business_line_id,
                        expense_account_id, net_amount, tax_amount)
                    VALUES (:tenant, :entity, :order, :lineNo, :item, :description, :quantity, :price, :discount, :tax,
                        :businessLine, :account, :net, :vat)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", entityId)
                    .param("order", orderId)
                    .param("lineNo", l.lineNo())
                    .param("item", l.itemCode())
                    .param("description", l.description())
                    .param("quantity", l.quantity())
                    .param("price", l.unitPrice())
                    .param("discount", l.discountPercent())
                    .param("tax", l.taxCode().name())
                    .param("businessLine", l.businessLineId())
                    .param("account", l.accountId())
                    .param("net", l.netAmount())
                    .param("vat", l.taxAmount())
                    .update();
        }
    }

    private static String currency(String requested, String supplierDefault) {
        return requested == null || requested.isBlank() ? supplierDefault : requested.toUpperCase();
    }

    public record OrderRequest(@NotNull UUID entityId, @NotNull UUID supplierId, LocalDate orderDate,
            LocalDate expectedDate, String currency, BigDecimal exchangeRate, String reference, String notes,
            UUID businessLineId, @NotEmpty List<LineInput> lines, UUID projectId) {
    }

    public record StatusChange(@NotBlank String status) {
    }

    public record BillFromOrder(@NotBlank String supplierInvoiceNumber, LocalDate billDate) {
    }

    public record Header(UUID id, UUID legalEntityId, String number, UUID supplierId, String supplierName,
            LocalDate orderDate, LocalDate expectedDate, String currency, BigDecimal exchangeRate, String status,
            String reference, String notes, BigDecimal subtotal, BigDecimal taxTotal, BigDecimal total,
            BigDecimal billed, String approvedByName, OffsetDateTime approvedAt, OffsetDateTime createdAt,
            UUID businessLineId, String businessLineName, UUID projectId, String projectNumber,
            String projectName) {
    }

    public record PurchaseOrder(Header header, List<SupplierBillService.LineView> lines) {
    }
}
