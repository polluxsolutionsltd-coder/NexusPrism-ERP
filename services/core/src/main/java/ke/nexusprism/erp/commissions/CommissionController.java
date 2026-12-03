package ke.nexusprism.erp.commissions;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.purchasing.SupplierBillService;
import ke.nexusprism.erp.purchasing.SupplierController;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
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

/** Commission agents, their agreements, the commission they earn, and paying it out. */
@RestController
@RequestMapping("/api/v1/commissions")
public class CommissionController {

    private final JdbcClient jdbc;
    private final CommissionService commissions;
    private final SupplierController suppliers;
    private final SupplierBillService bills;
    private final LegalEntityRepository entities;
    private final AuditService audit;

    public CommissionController(JdbcClient jdbc, CommissionService commissions, SupplierController suppliers,
            SupplierBillService bills, LegalEntityRepository entities, AuditService audit) {
        this.jdbc = jdbc;
        this.commissions = commissions;
        this.suppliers = suppliers;
        this.bills = bills;
        this.entities = entities;
        this.audit = audit;
    }

    // ---- agents ------------------------------------------------------------------------------

    @GetMapping("/agents")
    @PreAuthorize("hasAuthority('commissions.read')")
    @Transactional(readOnly = true)
    public List<CommissionService.Agent> agents() {
        return jdbc.sql(CommissionService.AGENT_SQL + " ORDER BY s.name")
                .query(CommissionService.Agent.class)
                .list();
    }

    /**
     * Adds an agent. Agents are paid as suppliers: pass {@code supplierId} to use an existing
     * supplier record, or {@code supplier} to create one.
     */
    @PostMapping("/agents")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('commissions.manage') and hasAuthority('purchasing.manage')")
    @Transactional
    public CommissionService.Agent createAgent(@Valid @RequestBody AgentRequest request) {
        UUID supplierId = request.supplierId();
        if (supplierId == null) {
            if (request.supplier() == null) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "Choose the agent's supplier record, or enter the agent's details");
            }
            supplierId = suppliers.create(request.supplier()).id();
        }
        UUID id;
        try {
            id = jdbc.sql("""
                    INSERT INTO commission_agents (tenant_id, supplier_id, notes) VALUES (:tenant, :supplier, :notes)
                    RETURNING id
                    """)
                    .param("tenant", TenantContext.require())
                    .param("supplier", supplierId)
                    .param("notes", request.notes())
                    .query(UUID.class)
                    .single();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "That supplier is already a commission agent");
        }
        audit.record(AuthenticatedUser.userId(), "COMMISSION_AGENT_CREATED", "commission_agent", id,
                Map.of("supplierId", supplierId));
        return commissions.agent(id);
    }

    /**
     * Updates an agent's notes and status and, when {@code name} is given, their details on
     * the supplier record they are paid through (which also needs {@code purchasing.manage}).
     */
    @PutMapping("/agents/{id}")
    @PreAuthorize("hasAuthority('commissions.manage')")
    @Transactional
    public CommissionService.Agent updateAgent(@PathVariable UUID id, @Valid @RequestBody AgentUpdate request) {
        var agent = commissions.agent(id);
        jdbc.sql("UPDATE commission_agents SET notes = :notes, is_active = :active WHERE id = :id")
                .param("notes", request.notes())
                .param("active", request.isActive() == null || request.isActive())
                .param("id", id)
                .update();
        if (request.name() != null) {
            var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
            boolean mayEditSupplier = auth != null && auth.getAuthorities().stream()
                    .anyMatch(a -> "purchasing.manage".equals(a.getAuthority()));
            if (!mayEditSupplier) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Changing an agent's details needs purchasing.manage");
            }
            if (request.name().isBlank()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The agent's name cannot be blank");
            }
            jdbc.sql("""
                    UPDATE suppliers SET name = :name, kra_pin = :pin, phone = :phone, email = :email,
                           bank_details = :bank
                    WHERE id = :supplier
                    """)
                    .param("name", request.name().trim())
                    .param("pin", blankToNull(request.kraPin()) == null ? null : request.kraPin().trim().toUpperCase())
                    .param("phone", blankToNull(request.phone()))
                    .param("email", blankToNull(request.email()))
                    .param("bank", blankToNull(request.bankDetails()))
                    .param("supplier", agent.supplierId())
                    .update();
        }
        audit.record(AuthenticatedUser.userId(), "COMMISSION_AGENT_UPDATED", "commission_agent", id, Map.of());
        return commissions.agent(id);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // ---- agreements --------------------------------------------------------------------------

    @GetMapping("/agreements")
    @PreAuthorize("hasAuthority('commissions.read')")
    @Transactional(readOnly = true)
    public List<CommissionService.Agreement> agreements(@RequestParam UUID entityId,
            @RequestParam(required = false) UUID agentId, @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) UUID documentId) {
        entities.require(entityId);
        return commissions.agreements(entityId, agentId, customerId, documentId);
    }

    @PostMapping("/agreements")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('commissions.manage')")
    @Transactional
    public CommissionService.Agreement createAgreement(@Valid @RequestBody AgreementRequest r) {
        return commissions.agreement(commissions.createAgreement(new CommissionService.AgreementInput(r.entityId(),
                r.agentId(), r.customerId(), r.businessLineId(), r.basis(), r.rate(), r.fixedAmount(), r.term(),
                r.payableOn(), r.quotationId(), r.invoiceId(), r.startDate(), r.endDate(), r.notes())));
    }

    @PostMapping("/agreements/{id}/end")
    @PreAuthorize("hasAuthority('commissions.manage')")
    @Transactional
    public CommissionService.Agreement endAgreement(@PathVariable UUID id, @RequestBody(required = false) EndRequest r) {
        commissions.endAgreement(id, r == null ? null : r.endDate());
        return commissions.agreement(id);
    }

    // ---- commissions -------------------------------------------------------------------------

    @GetMapping
    @PreAuthorize("hasAuthority('commissions.read')")
    @Transactional(readOnly = true)
    public List<CommissionService.CommissionView> list(@RequestParam UUID entityId,
            @RequestParam(required = false) UUID agentId, @RequestParam(required = false) UUID businessLineId,
            @RequestParam(required = false) UUID invoiceId, @RequestParam(required = false) String status) {
        entities.require(entityId);
        return commissions.list(entityId, agentId, businessLineId, invoiceId, status);
    }

    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('commissions.read')")
    @Transactional(readOnly = true)
    public List<CommissionService.AgentSummary> summary(@RequestParam UUID entityId,
            @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        return commissions.summary(entityId, businessLineId);
    }

    /** Puts what is due to an agent on a draft bill, to post and pay under Purchasing. */
    @PostMapping("/payouts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('commissions.manage') and hasAuthority('purchasing.manage')")
    @Transactional
    public SupplierBillService.Bill payout(@Valid @RequestBody PayoutRequest r) {
        return bills.get(commissions.payout(new CommissionService.PayoutInput(r.entityId(), r.agentId(),
                r.commissionIds(), r.supplierInvoiceNumber(), r.billDate(), r.taxCode())));
    }

    // ---- requests ----------------------------------------------------------------------------

    public record AgentRequest(UUID supplierId, @Valid SupplierController.SupplierInput supplier, String notes) {
    }

    public record AgentUpdate(String notes, Boolean isActive, String name,
            @jakarta.validation.constraints.Pattern(regexp = "^$|[A-Za-z][0-9]{9}[A-Za-z]",
                    message = "must look like P051234567X") String kraPin,
            String phone, @jakarta.validation.constraints.Email String email, String bankDetails) {
    }

    public record AgreementRequest(@NotNull UUID entityId, @NotNull UUID agentId, UUID customerId,
            UUID businessLineId, String basis, BigDecimal rate, BigDecimal fixedAmount, String term,
            String payableOn, UUID quotationId, UUID invoiceId, LocalDate startDate, LocalDate endDate,
            String notes) {
    }

    public record EndRequest(LocalDate endDate) {
    }

    public record PayoutRequest(@NotNull UUID entityId, @NotNull UUID agentId, List<UUID> commissionIds,
            String supplierInvoiceNumber, LocalDate billDate, String taxCode) {
    }
}
