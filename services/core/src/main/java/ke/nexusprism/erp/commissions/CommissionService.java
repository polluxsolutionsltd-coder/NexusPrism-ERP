package ke.nexusprism.erp.commissions;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.accounting.AccountRepository;
import ke.nexusprism.erp.accounting.Money;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.documents.BusinessLines;
import ke.nexusprism.erp.documents.DocumentMath;
import ke.nexusprism.erp.documents.DocumentMath.LineInput;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.purchasing.SupplierBillService;
import ke.nexusprism.erp.sales.SalesInvoiceService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Commissions for agents who introduce business.
 *
 * <p>When an invoice is posted, each running agreement for its customer earns a commission:
 * a percentage of the invoice before VAT (only the lines of the agreement's business line,
 * if it has one), or a fixed amount. What is due is worked out from the invoice as it stands:
 * credit notes reduce the commission in proportion, and for agreements payable on payment
 * only the share the customer has paid is due. Paying out puts what is due on a draft
 * supplier bill to the agent, charged to the "Commissions paid" account with each
 * commission's business line, which is then posted and paid like any other bill.
 */
@Service
public class CommissionService {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AccountRepository accounts;
    private final SalesInvoiceService invoices;
    private final SupplierBillService bills;
    private final AuditService audit;

    public CommissionService(JdbcClient jdbc, LegalEntityRepository entities, AccountRepository accounts,
            SalesInvoiceService invoices, SupplierBillService bills, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.accounts = accounts;
        this.invoices = invoices;
        this.bills = bills;
        this.audit = audit;
    }

    // ------------------------------------------------------------------------------------
    // Agreements
    // ------------------------------------------------------------------------------------

    public record AgreementInput(UUID entityId, UUID agentId, UUID customerId, UUID businessLineId, String basis,
            BigDecimal rate, BigDecimal fixedAmount, String term, String payableOn, UUID quotationId,
            UUID invoiceId, LocalDate startDate, LocalDate endDate, String notes) {
    }

    public UUID createAgreement(AgreementInput in) {
        var entity = entities.require(in.entityId());
        var agent = agent(in.agentId());
        if (!agent.isActive()) {
            throw unprocessable("Agent " + agent.name() + " is inactive");
        }
        UUID businessLine = BusinessLines.requireActive(jdbc, in.businessLineId());
        String basis = upper(in.basis(), "PERCENT");
        String term = upper(in.term(), "RECURRING");
        String payableOn = upper(in.payableOn(), "PAYMENT");
        BigDecimal rate = null;
        BigDecimal fixed = null;
        if (basis.equals("PERCENT")) {
            if (in.rate() == null || in.rate().signum() <= 0 || in.rate().compareTo(BigDecimal.valueOf(100)) > 0) {
                throw unprocessable("Enter a commission rate above 0 and up to 100%");
            }
            rate = in.rate().setScale(4, RoundingMode.HALF_UP);
        } else if (basis.equals("FIXED")) {
            if (in.fixedAmount() == null || in.fixedAmount().signum() <= 0) {
                throw unprocessable("Enter the fixed commission per invoice, above zero");
            }
            fixed = Money.of(in.fixedAmount());
        } else {
            throw unprocessable("The commission basis is PERCENT or FIXED");
        }
        if (!term.equals("RECURRING") && !term.equals("ONE_OFF")) {
            throw unprocessable("The term is RECURRING or ONE_OFF");
        }
        if (!payableOn.equals("INVOICE") && !payableOn.equals("PAYMENT")) {
            throw unprocessable("Commission is payable on INVOICE or on PAYMENT");
        }
        if (term.equals("RECURRING") && (in.quotationId() != null || in.invoiceId() != null)) {
            throw unprocessable("Only a one-off commission is tied to a quotation or invoice");
        }
        UUID customerId = in.customerId();
        LocalDate documentDate = null;
        if (in.invoiceId() != null) {
            var inv = invoices.header(in.invoiceId(), false);
            if (!inv.legalEntityId().equals(entity.id()) || !inv.kind().equals("INVOICE")) {
                throw unprocessable("Invoice " + inv.number() + " is not an invoice of this company");
            }
            customerId = customerId != null ? customerId : inv.customerId();
            if (!inv.customerId().equals(customerId)) {
                throw unprocessable("Invoice " + inv.number() + " is for another customer");
            }
            documentDate = inv.invoiceDate();
        }
        if (in.quotationId() != null) {
            var q = jdbc.sql("SELECT number, customer_id, legal_entity_id, quote_date FROM quotations WHERE id = :id")
                    .param("id", in.quotationId())
                    .query((rs, n) -> new Object[] {rs.getString(1), rs.getObject(2, UUID.class),
                            rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class)})
                    .optional()
                    .orElseThrow(() -> unprocessable("Quotation not found"));
            if (!entity.id().equals(q[2])) {
                throw unprocessable("Quotation " + q[0] + " is not a quotation of this company");
            }
            customerId = customerId != null ? customerId : (UUID) q[1];
            if (!q[1].equals(customerId)) {
                throw unprocessable("Quotation " + q[0] + " is for another customer");
            }
            documentDate = (LocalDate) q[3];
        }
        if (customerId == null) {
            throw unprocessable("Choose the customer the agent introduced");
        }
        // A commission tied to a document runs from the document's date.
        LocalDate start = in.startDate() != null ? in.startDate()
                : documentDate != null ? documentDate : LocalDate.now();
        if (in.endDate() != null && in.endDate().isBefore(start)) {
            throw unprocessable("The end date cannot be before the start date");
        }

        UUID id = jdbc.sql("""
                INSERT INTO commission_agreements (tenant_id, legal_entity_id, agent_id, customer_id, business_line_id,
                    basis, rate, fixed_amount, term, payable_on, quotation_id, invoice_id, start_date, end_date, notes,
                    created_by)
                VALUES (:tenant, :entity, :agent, :customer, :businessLine, :basis, :rate, :fixed, :term, :payableOn,
                    :quotation, :invoice, :start, :end, :notes, :user)
                RETURNING id
                """)
                .param("tenant", TenantContext.require())
                .param("entity", entity.id())
                .param("agent", agent.id())
                .param("customer", customerId)
                .param("businessLine", businessLine)
                .param("basis", basis)
                .param("rate", rate)
                .param("fixed", fixed)
                .param("term", term)
                .param("payableOn", payableOn)
                .param("quotation", in.quotationId())
                .param("invoice", in.invoiceId())
                .param("start", start)
                .param("end", in.endDate())
                .param("notes", blankToNull(in.notes()))
                .param("user", AuthenticatedUser.userIdOrNull())
                .query(UUID.class)
                .single();
        audit.record(AuthenticatedUser.userId(), "COMMISSION_AGREEMENT_CREATED", "commission_agreement", id,
                Map.of("agent", agent.name(), "basis", basis, "term", term));

        // Invoices already posted inside the agreement's dates earn commission too.
        List<UUID> posted = jdbc.sql("""
                SELECT id FROM sales_invoices
                WHERE legal_entity_id = :entity AND customer_id = :customer AND kind = 'INVOICE' AND status = 'POSTED'
                  AND invoice_date >= :start AND (CAST(:end AS date) IS NULL OR invoice_date <= :end)
                ORDER BY invoice_date, posted_at
                """)
                .param("entity", entity.id())
                .param("customer", customerId)
                .param("start", start)
                .param("end", in.endDate())
                .query(UUID.class)
                .list();
        for (UUID invoiceId : posted) {
            accrue(invoiceId);
        }
        return id;
    }

    /** Stops an agreement: invoices dated after {@code endDate} no longer earn commission. */
    public void endAgreement(UUID id, LocalDate endDate) {
        var a = agreement(id);
        LocalDate end = endDate != null ? endDate : LocalDate.now();
        if (end.isBefore(a.startDate())) {
            throw unprocessable("The end date cannot be before the start date (" + a.startDate() + ")");
        }
        jdbc.sql("UPDATE commission_agreements SET status = 'ENDED', end_date = :end WHERE id = :id")
                .param("end", end)
                .param("id", id)
                .update();
        audit.record(AuthenticatedUser.userId(), "COMMISSION_AGREEMENT_ENDED", "commission_agreement", id,
                Map.of("endDate", end.toString()));
    }

    // ------------------------------------------------------------------------------------
    // Earning commission
    // ------------------------------------------------------------------------------------

    /** Runs inside the posting transaction, so a failure here stops the invoice from posting. */
    @EventListener
    public void onInvoicePosted(SalesInvoiceService.InvoicePosted event) {
        if (event.kind().equals("INVOICE")) {
            accrue(event.invoiceId());
        }
    }

    /** Records the commission each matching agreement earns on a posted invoice. */
    void accrue(UUID invoiceId) {
        var inv = invoices.header(invoiceId, false);
        if (!inv.kind().equals("INVOICE") || !inv.status().equals("POSTED") || inv.total().signum() == 0) {
            return;
        }
        List<Agreement> matching = jdbc.sql(AGREEMENT_SQL + """
                 WHERE a.legal_entity_id = :entity AND a.customer_id = :customer AND a.status = 'ACTIVE'
                   AND a.start_date <= :date AND (a.end_date IS NULL OR a.end_date >= :date)
                   AND NOT EXISTS (SELECT 1 FROM commissions c WHERE c.agreement_id = a.id AND c.invoice_id = :invoice)
                   AND (a.term = 'RECURRING'
                        OR a.invoice_id = :invoice
                        OR (a.quotation_id IS NOT NULL AND a.quotation_id = CAST(:quotation AS uuid))
                        OR (a.invoice_id IS NULL AND a.quotation_id IS NULL))
                 ORDER BY a.created_at
                """)
                .param("entity", inv.legalEntityId())
                .param("customer", inv.customerId())
                .param("date", inv.invoiceDate())
                .param("invoice", invoiceId)
                .param("quotation", inv.quotationId())
                .query(Agreement.class)
                .list();
        if (matching.isEmpty()) {
            return;
        }
        var lines = invoices.lines(invoiceId);
        for (Agreement a : matching) {
            BigDecimal net = lines.stream()
                    .filter(l -> a.businessLineId() == null || a.businessLineId().equals(l.businessLineId()))
                    .map(SalesInvoiceService.LineView::netAmount)
                    .reduce(Money.ZERO, BigDecimal::add);
            if (net.signum() == 0) {
                continue; // nothing on this invoice belongs to the agreement's business line
            }
            BigDecimal base = DocumentMath.toBase(net, inv.exchangeRate());
            BigDecimal amount = a.basis().equals("PERCENT")
                    ? Money.of(base.multiply(a.rate()).movePointLeft(2))
                    : a.fixedAmount();
            if (amount.signum() <= 0) {
                continue;
            }
            UUID businessLine = a.businessLineId() != null ? a.businessLineId() : inv.businessLineId();
            jdbc.sql("""
                    INSERT INTO commissions (tenant_id, legal_entity_id, agreement_id, agent_id, invoice_id,
                        business_line_id, base_amount, amount, payable_on)
                    VALUES (:tenant, :entity, :agreement, :agent, :invoice, :businessLine, :base, :amount, :payableOn)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", inv.legalEntityId())
                    .param("agreement", a.id())
                    .param("agent", a.agentId())
                    .param("invoice", invoiceId)
                    .param("businessLine", businessLine)
                    .param("base", base)
                    .param("amount", amount)
                    .param("payableOn", a.payableOn())
                    .update();
            if (a.term().equals("ONE_OFF")) {
                jdbc.sql("UPDATE commission_agreements SET status = 'ENDED' WHERE id = :id").param("id", a.id()).update();
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // Paying out
    // ------------------------------------------------------------------------------------

    public record PayoutInput(UUID entityId, UUID agentId, List<UUID> commissionIds, String supplierInvoiceNumber,
            LocalDate billDate, String taxCode) {
    }

    /**
     * Puts what is due to an agent (all of it, or the commissions named) on a draft bill from
     * the agent's supplier record. Returns the bill id.
     */
    public UUID payout(PayoutInput in) {
        var entity = entities.require(in.entityId());
        var agent = agent(in.agentId());
        // Lock the agent so two payouts cannot bill the same commission at once.
        jdbc.sql("SELECT 1 FROM commission_agents WHERE id = :id FOR UPDATE").param("id", agent.id())
                .query(Integer.class).optional();
        List<CommissionView> due = list(entity.id(), agent.id(), null, null, null).stream()
                .filter(c -> c.payableNow().signum() > 0)
                .filter(c -> in.commissionIds() == null || in.commissionIds().isEmpty()
                        || in.commissionIds().contains(c.id()))
                .toList();
        if (due.isEmpty()) {
            throw unprocessable("Nothing is due to " + agent.name() + " yet");
        }
        String taxCode = in.taxCode() == null || in.taxCode().isBlank() ? "D" : in.taxCode().trim().toUpperCase();
        UUID account = commissionAccount(entity.id());
        List<LineInput> lines = new ArrayList<>();
        for (CommissionView c : due) {
            String what = c.basis().equals("PERCENT")
                    ? "Commission " + c.rate().stripTrailingZeros().toPlainString() + "% on " + c.invoiceNumber()
                    : "Commission on " + c.invoiceNumber();
            lines.add(new LineInput(null, what + " · " + c.customerName()
                    + (c.businessLineName() != null ? " · " + c.businessLineName() : ""),
                    BigDecimal.ONE, c.payableNow(), BigDecimal.ZERO, taxCode, c.businessLineId(), account));
        }
        LocalDate date = in.billDate() != null ? in.billDate() : LocalDate.now();
        String reference = in.supplierInvoiceNumber() != null && !in.supplierInvoiceNumber().isBlank()
                ? in.supplierInvoiceNumber().trim()
                : "COMM-" + date.toString().replace("-", "") + "-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        UUID billId = bills.createDraft(new SupplierBillService.BillInput(entity.id(), agent.supplierId(), reference,
                date, null, entity.baseCurrency(), null, null,
                "Commission statement for " + agent.name() + ": " + due.size() + " invoice(s).",
                BusinessLines.common(due.stream().map(CommissionView::businessLineId).toList()), lines));
        for (CommissionView c : due) {
            jdbc.sql("""
                    INSERT INTO commission_payouts (tenant_id, legal_entity_id, commission_id, bill_id, amount)
                    VALUES (:tenant, :entity, :commission, :bill, :amount)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", entity.id())
                    .param("commission", c.id())
                    .param("bill", billId)
                    .param("amount", c.payableNow())
                    .update();
        }
        audit.record(AuthenticatedUser.userId(), "COMMISSION_BILLED", "supplier_bill", billId,
                Map.of("agent", agent.name(), "commissions", due.size()));
        return billId;
    }

    private UUID commissionAccount(UUID entityId) {
        try {
            return accounts.requireSystem(entityId, "COMMISSION").id();
        } catch (ApiException e) {
            return accounts.requireSystem(entityId, "GENERAL_EXPENSE").id();
        }
    }

    // ------------------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------------------

    public record Agent(UUID id, UUID supplierId, String code, String name, String kraPin, String phone,
            String email, String bankDetails, String notes, boolean isActive) {
    }

    static final String AGENT_SQL = """
            SELECT g.id, g.supplier_id, s.code, s.name, s.kra_pin, s.phone, s.email, s.bank_details, g.notes,
                   g.is_active
            FROM commission_agents g JOIN suppliers s ON s.id = g.supplier_id
            """;

    public Agent agent(UUID id) {
        return jdbc.sql(AGENT_SQL + " WHERE g.id = :id")
                .param("id", id)
                .query(Agent.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Commission agent not found"));
    }

    public record Agreement(UUID id, UUID legalEntityId, UUID agentId, String agentName, UUID customerId,
            String customerName, UUID businessLineId, String businessLineName, String basis, BigDecimal rate,
            BigDecimal fixedAmount, String term, String payableOn, UUID quotationId, String quotationNumber,
            UUID invoiceId, String invoiceNumber, LocalDate startDate, LocalDate endDate, String status,
            String notes, OffsetDateTime createdAt) {
    }

    static final String AGREEMENT_SQL = """
            SELECT a.id, a.legal_entity_id, a.agent_id, s.name AS agent_name, a.customer_id, c.name AS customer_name,
                   a.business_line_id, bl.name AS business_line_name, a.basis, a.rate, a.fixed_amount, a.term,
                   a.payable_on, a.quotation_id, q.number AS quotation_number, a.invoice_id, i.number AS invoice_number,
                   a.start_date, a.end_date, a.status, a.notes, a.created_at
            FROM commission_agreements a
            JOIN commission_agents g ON g.id = a.agent_id
            JOIN suppliers s ON s.id = g.supplier_id
            JOIN customers c ON c.id = a.customer_id
            LEFT JOIN business_lines bl ON bl.id = a.business_line_id
            LEFT JOIN quotations q ON q.id = a.quotation_id
            LEFT JOIN sales_invoices i ON i.id = a.invoice_id
            """;

    public Agreement agreement(UUID id) {
        return jdbc.sql(AGREEMENT_SQL + " WHERE a.id = :id")
                .param("id", id)
                .query(Agreement.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Commission agreement not found"));
    }

    public List<Agreement> agreements(UUID entityId, UUID agentId, UUID customerId, UUID documentId) {
        return jdbc.sql(AGREEMENT_SQL + """
                 WHERE a.legal_entity_id = :entity
                   AND (CAST(:agent AS uuid) IS NULL OR a.agent_id = :agent)
                   AND (CAST(:customer AS uuid) IS NULL OR a.customer_id = :customer)
                   AND (CAST(:document AS uuid) IS NULL OR a.quotation_id = :document OR a.invoice_id = :document)
                 ORDER BY a.status, s.name, c.name
                """)
                .param("entity", entityId)
                .param("agent", agentId)
                .param("customer", customerId)
                .param("document", documentId)
                .query(Agreement.class)
                .list();
    }

    /**
     * A commission and where it stands, in the company's base currency. {@code earned} is the
     * commission after credit notes, or for agreements payable on payment, the share the
     * customer has paid; {@code payableNow} is what is earned and not yet on a live bill.
     */
    public record CommissionView(UUID id, UUID agreementId, UUID agentId, String agentName, UUID invoiceId,
            String invoiceNumber, LocalDate invoiceDate, UUID customerId, String customerName, UUID businessLineId,
            String businessLineName, String basis, BigDecimal rate, String payableOn, BigDecimal baseAmount,
            BigDecimal amount, BigDecimal amountAfterCredits, BigDecimal earned, BigDecimal billed, BigDecimal paid,
            BigDecimal payableNow, String status) {
    }

    /** Commissions of a company, optionally for one agent, business line, invoice or status. */
    public List<CommissionView> list(UUID entityId, UUID agentId, UUID businessLineId, UUID invoiceId, String status) {
        List<CommissionView> rows = jdbc.sql("""
                WITH x AS (
                    SELECT c.*, i.number AS invoice_number, i.invoice_date, i.customer_id, cu.name AS customer_name,
                           s.name AS agent_name, bl.name AS business_line_name, a.basis, a.rate,
                           round(c.amount * (i.total - i.amount_credited) / i.total, 2) AS adjusted,
                           round(c.amount * i.amount_paid / i.total, 2) AS paid_share,
                           coalesce((SELECT sum(p.amount) FROM commission_payouts p JOIN supplier_bills b ON b.id = p.bill_id
                                     WHERE p.commission_id = c.id AND b.status <> 'CANCELLED'), 0) AS billed,
                           coalesce((SELECT sum(p.amount) FROM commission_payouts p JOIN supplier_bills b ON b.id = p.bill_id
                                     WHERE p.commission_id = c.id AND b.status = 'POSTED'
                                       AND b.amount_paid + b.amount_credited >= b.total), 0) AS paid
                    FROM commissions c
                    JOIN sales_invoices i ON i.id = c.invoice_id
                    JOIN customers cu ON cu.id = i.customer_id
                    JOIN commission_agreements a ON a.id = c.agreement_id
                    JOIN commission_agents g ON g.id = c.agent_id
                    JOIN suppliers s ON s.id = g.supplier_id
                    LEFT JOIN business_lines bl ON bl.id = c.business_line_id
                    WHERE c.legal_entity_id = :entity
                      AND (CAST(:agent AS uuid) IS NULL OR c.agent_id = :agent)
                      AND (CAST(:businessLine AS uuid) IS NULL OR c.business_line_id = :businessLine)
                      AND (CAST(:invoice AS uuid) IS NULL OR c.invoice_id = :invoice)
                )
                SELECT id, agreement_id, agent_id, agent_name, invoice_id, invoice_number, invoice_date, customer_id,
                       customer_name, business_line_id, business_line_name, basis, rate, payable_on, base_amount,
                       amount, adjusted, paid_share, billed, paid
                FROM x ORDER BY invoice_date DESC, invoice_number DESC
                LIMIT 1000
                """)
                .param("entity", entityId)
                .param("agent", agentId)
                .param("businessLine", businessLineId)
                .param("invoice", invoiceId)
                .query((rs, n) -> {
                    String payableOn = rs.getString("payable_on");
                    BigDecimal adjusted = rs.getBigDecimal("adjusted");
                    BigDecimal earned = payableOn.equals("INVOICE") ? adjusted
                            : rs.getBigDecimal("paid_share").min(adjusted);
                    BigDecimal billed = rs.getBigDecimal("billed");
                    BigDecimal paid = rs.getBigDecimal("paid");
                    BigDecimal payableNow = earned.subtract(billed).max(Money.ZERO);
                    String state;
                    if (adjusted.signum() == 0) {
                        state = "CREDITED";
                    } else if (billed.compareTo(adjusted) >= 0) {
                        state = paid.compareTo(billed) >= 0 ? "PAID" : "BILLED";
                    } else if (payableNow.signum() > 0) {
                        state = "DUE";
                    } else {
                        state = "AWAITING_PAYMENT";
                    }
                    return new CommissionView(rs.getObject("id", UUID.class),
                            rs.getObject("agreement_id", UUID.class), rs.getObject("agent_id", UUID.class),
                            rs.getString("agent_name"), rs.getObject("invoice_id", UUID.class),
                            rs.getString("invoice_number"), rs.getObject("invoice_date", LocalDate.class),
                            rs.getObject("customer_id", UUID.class), rs.getString("customer_name"),
                            rs.getObject("business_line_id", UUID.class), rs.getString("business_line_name"),
                            rs.getString("basis"), rs.getBigDecimal("rate"), payableOn,
                            rs.getBigDecimal("base_amount"), rs.getBigDecimal("amount"), adjusted, earned, billed,
                            paid, payableNow, state);
                })
                .list();
        return status == null || status.isBlank() ? rows
                : rows.stream().filter(r -> r.status().equalsIgnoreCase(status)).toList();
    }

    public record AgentSummary(UUID agentId, String agentName, BigDecimal earned, BigDecimal billed,
            BigDecimal paid, BigDecimal payableNow, BigDecimal awaitingPayment) {
    }

    /** Totals per agent for a company, optionally for one business line. */
    public List<AgentSummary> summary(UUID entityId, UUID businessLineId) {
        Map<UUID, BigDecimal[]> totals = new LinkedHashMap<>();
        Map<UUID, String> names = new LinkedHashMap<>();
        for (CommissionView c : list(entityId, null, businessLineId, null, null)) {
            names.putIfAbsent(c.agentId(), c.agentName());
            BigDecimal[] t = totals.computeIfAbsent(c.agentId(),
                    k -> new BigDecimal[] {Money.ZERO, Money.ZERO, Money.ZERO, Money.ZERO, Money.ZERO});
            t[0] = t[0].add(c.earned());
            t[1] = t[1].add(c.billed());
            t[2] = t[2].add(c.paid());
            t[3] = t[3].add(c.payableNow());
            // Earned once the customer pays the rest of the invoice.
            t[4] = t[4].add(c.amountAfterCredits().subtract(c.earned()).max(Money.ZERO));
        }
        List<AgentSummary> out = new ArrayList<>();
        totals.forEach((id, t) -> out.add(new AgentSummary(id, names.get(id), t[0], t[1], t[2], t[3], t[4])));
        out.sort((a, b) -> a.agentName().compareToIgnoreCase(b.agentName()));
        return out;
    }

    // ------------------------------------------------------------------------------------
    // Statements
    // ------------------------------------------------------------------------------------

    /** What an ongoing agreement has earned lately, and what that suggests for the year ahead. */
    public record Projection(UUID agreementId, String customerName, String businessLineName, String basis,
            BigDecimal rate, BigDecimal fixedAmount, String payableOn, LocalDate startDate, LocalDate endDate,
            BigDecimal lastTwelveMonths, int monthsCounted, BigDecimal monthlyAverage, BigDecimal nextTwelveMonths) {
    }

    public record Statement(Agent agent, LocalDate from, LocalDate to, UUID customerId, List<CommissionView> rows,
            BigDecimal earned, BigDecimal paid, BigDecimal billedUnpaid, BigDecimal dueNotBilled,
            BigDecimal awaitingCustomer, BigDecimal balance, List<Projection> projections) {
    }

    /**
     * A private statement for one agent: each commission and where it stands, the totals, and
     * for agreements that run for the life of the business, a projection from the last twelve
     * months. Optionally for one customer and a range of invoice dates.
     */
    public Statement statement(UUID entityId, UUID agentId, UUID customerId, LocalDate from, LocalDate to) {
        var agent = agent(agentId);
        List<CommissionView> rows = list(entityId, agentId, null, null, null).stream()
                .filter(c -> customerId == null || customerId.equals(c.customerId()))
                .filter(c -> from == null || !c.invoiceDate().isBefore(from))
                .filter(c -> to == null || !c.invoiceDate().isAfter(to))
                .sorted((a, b) -> a.invoiceDate().compareTo(b.invoiceDate()) != 0
                        ? a.invoiceDate().compareTo(b.invoiceDate()) : a.invoiceNumber().compareTo(b.invoiceNumber()))
                .toList();
        BigDecimal earned = Money.ZERO;
        BigDecimal paid = Money.ZERO;
        BigDecimal billed = Money.ZERO;
        BigDecimal due = Money.ZERO;
        BigDecimal awaiting = Money.ZERO;
        for (CommissionView c : rows) {
            earned = earned.add(c.earned());
            paid = paid.add(c.paid());
            billed = billed.add(c.billed());
            due = due.add(c.payableNow());
            awaiting = awaiting.add(c.amountAfterCredits().subtract(c.earned()).max(Money.ZERO));
        }

        // Projection: the commission on invoices of the last twelve months (or since the
        // agreement started, if later), averaged per month.
        LocalDate today = LocalDate.now();
        LocalDate yearAgo = today.minusMonths(12);
        List<CommissionView> all = list(entityId, agentId, null, null, null);
        List<Projection> projections = new ArrayList<>();
        for (Agreement a : agreements(entityId, agentId, customerId, null)) {
            if (!a.term().equals("RECURRING") || !a.status().equals("ACTIVE")
                    || (a.endDate() != null && a.endDate().isBefore(today))) {
                continue;
            }
            LocalDate since = a.startDate().isAfter(yearAgo) ? a.startDate() : yearAgo;
            BigDecimal recent = all.stream()
                    .filter(c -> c.agreementId().equals(a.id()) && c.invoiceDate().isAfter(since.minusDays(1)))
                    .map(CommissionView::amountAfterCredits)
                    .reduce(Money.ZERO, BigDecimal::add);
            int months = (int) Math.max(1, Math.min(12, java.time.temporal.ChronoUnit.MONTHS.between(since, today) + 1));
            BigDecimal monthly = recent.divide(BigDecimal.valueOf(months), 2, RoundingMode.HALF_UP);
            projections.add(new Projection(a.id(), a.customerName(), a.businessLineName(), a.basis(), a.rate(),
                    a.fixedAmount(), a.payableOn(), a.startDate(), a.endDate(), recent, months, monthly,
                    Money.of(monthly.multiply(BigDecimal.valueOf(12)))));
        }
        return new Statement(agent, from, to, customerId, rows, earned, paid, billed.subtract(paid).max(Money.ZERO),
                due, awaiting, earned.subtract(paid), projections);
    }

    private static String upper(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s.trim().toUpperCase();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
