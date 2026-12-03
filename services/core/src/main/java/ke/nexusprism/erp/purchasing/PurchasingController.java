package ke.nexusprism.erp.purchasing;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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
import ke.nexusprism.erp.sales.SalesInvoiceController;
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
@RequestMapping("/api/v1/purchasing")
public class PurchasingController {

    private final SupplierBillService bills;
    private final SupplierPaymentService payments;
    private final LegalEntityRepository entities;
    private final JdbcClient jdbc;
    private final AuditService audit;

    public PurchasingController(SupplierBillService bills, SupplierPaymentService payments,
            LegalEntityRepository entities, JdbcClient jdbc, AuditService audit) {
        this.bills = bills;
        this.payments = payments;
        this.entities = entities;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    // ---- bills -------------------------------------------------------------------------------

    @GetMapping("/bills")
    @PreAuthorize("hasAuthority('purchasing.read')")
    @Transactional(readOnly = true)
    public List<SupplierBillService.Header> list(@RequestParam UUID entityId,
            @RequestParam(required = false) UUID supplierId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "false") boolean openOnly,
            @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        return jdbc.sql(SupplierBillService.HEADER_SQL + """
                 WHERE b.legal_entity_id = :entity
                   AND (CAST(:supplier AS uuid) IS NULL OR b.supplier_id = :supplier)
                   AND (CAST(:status AS text) IS NULL OR b.status = :status)
                   AND (CAST(:businessLine AS uuid) IS NULL OR b.business_line_id = :businessLine)
                   AND (NOT :openOnly OR (b.status = 'POSTED' AND b.total > b.amount_paid + b.amount_credited))
                 ORDER BY b.bill_date DESC, b.created_at DESC
                 LIMIT 500
                """)
                .param("entity", entityId)
                .param("supplier", supplierId)
                .param("status", status)
                .param("openOnly", openOnly)
                .param("businessLine", businessLineId)
                .query(SupplierBillService.Header.class)
                .list();
    }

    @GetMapping("/bills/{id}")
    @PreAuthorize("hasAuthority('purchasing.read')")
    @Transactional(readOnly = true)
    public SupplierBillService.Bill get(@PathVariable UUID id) {
        return bills.get(id);
    }

    @PostMapping("/bills")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('purchasing.manage')")
    @Transactional
    public SupplierBillService.Bill create(@Valid @RequestBody BillRequest request) {
        UUID id = bills.createDraft(request.toInput());
        ProjectLinks.assign(jdbc, ProjectLinks.DocumentType.BILL, id, request.projectId());
        audit.record(AuthenticatedUser.userId(), "BILL_DRAFTED", "supplier_bill", id,
                Map.of("supplierInvoice", request.supplierInvoiceNumber()));
        return bills.get(id);
    }

    @PutMapping("/bills/{id}")
    @PreAuthorize("hasAuthority('purchasing.manage')")
    @Transactional
    public SupplierBillService.Bill update(@PathVariable UUID id, @Valid @RequestBody BillRequest request) {
        bills.updateDraft(id, request.toInput());
        ProjectLinks.assign(jdbc, ProjectLinks.DocumentType.BILL, id, request.projectId());
        return bills.get(id);
    }

    @PostMapping("/bills/{id}/post")
    @PreAuthorize("hasAuthority('purchasing.post')")
    @Transactional
    public SupplierBillService.Bill post(@PathVariable UUID id) {
        bills.post(id);
        return bills.get(id);
    }

    @PostMapping("/bills/{id}/cancel")
    @PreAuthorize("hasAuthority('purchasing.manage')")
    @Transactional
    public SupplierBillService.Bill cancel(@PathVariable UUID id) {
        bills.cancelDraft(id);
        return bills.get(id);
    }

    // ---- payments ----------------------------------------------------------------------------

    @GetMapping("/payments")
    @PreAuthorize("hasAuthority('purchasing.read')")
    @Transactional(readOnly = true)
    public List<SupplierPaymentService.PaymentView> payments(@RequestParam UUID entityId,
            @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        return payments.list(entityId, businessLineId);
    }

    @GetMapping("/payments/{id}")
    @PreAuthorize("hasAuthority('purchasing.read')")
    @Transactional(readOnly = true)
    public SupplierPaymentService.Payment payment(@PathVariable UUID id) {
        return payments.get(id);
    }

    @PostMapping("/payments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('purchasing.post')")
    @Transactional
    public SupplierPaymentService.Payment recordPayment(@Valid @RequestBody PaymentRequest request) {
        return payments.get(payments.record(new SupplierPaymentService.PaymentInput(request.entityId(),
                request.supplierId(), request.paymentDate(), request.currency(), request.exchangeRate(),
                request.method(), request.reference(), request.bankAccountId(), request.amount(),
                request.withheldVat(), request.withheldTax(), request.businessLineId(), request.allocations())));
    }

    // ---- payables ageing ---------------------------------------------------------------------

    @GetMapping("/reports/ap-aging")
    @PreAuthorize("hasAuthority('purchasing.read')")
    @Transactional(readOnly = true)
    public List<SalesInvoiceController.AgingRow> aging(@RequestParam UUID entityId,
            @RequestParam(required = false) LocalDate asOf, @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        return SalesInvoiceController.agingRows(jdbc, "supplier_bills", "supplier_id", "suppliers", "bill_date", "",
                entityId, asOf, businessLineId);
    }

    public record BillRequest(@NotNull UUID entityId, @NotNull UUID supplierId, @NotBlank String supplierInvoiceNumber,
            LocalDate billDate, LocalDate dueDate, String currency, BigDecimal exchangeRate, String notes,
            UUID businessLineId, @NotEmpty List<LineInput> lines, UUID projectId) {

        SupplierBillService.BillInput toInput() {
            return new SupplierBillService.BillInput(entityId, supplierId, supplierInvoiceNumber, billDate, dueDate,
                    currency, exchangeRate, null, notes, businessLineId, lines);
        }
    }

    public record PaymentRequest(@NotNull UUID entityId, @NotNull UUID supplierId, LocalDate paymentDate,
            String currency, BigDecimal exchangeRate, String method, String reference, @NotNull UUID bankAccountId,
            @NotNull BigDecimal amount, BigDecimal withheldVat, BigDecimal withheldTax, UUID businessLineId,
            @NotEmpty List<SupplierPaymentService.Allocation> allocations) {
    }
}
