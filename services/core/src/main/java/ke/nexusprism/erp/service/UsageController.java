package ke.nexusprism.erp.service;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.accounting.Money;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.documents.DocumentMath;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.sales.SalesInvoiceService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Metered service contracts. A contract can name a usage metric that its devices report (such
 * as weighings or transactions), how much the fee includes per period and the price of each
 * unit above that. Usage is billed after each period ends (in arrears), over the contract's
 * covered assets, in the same periods as its fee. A period counts from the first usage
 * received for the contract; one that stays within the allowance is recorded with no invoice.
 */
@RestController
@RequestMapping("/api/v1/service/usage")
public class UsageController {

    private static final String LIVE = """
            (b.invoice_id IS NULL OR EXISTS (SELECT 1 FROM sales_invoices si
                                             WHERE si.id = b.invoice_id AND si.status <> 'CANCELLED'))""";

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final SalesInvoiceService invoices;
    private final AuditService audit;

    public UsageController(JdbcClient jdbc, LegalEntityRepository entities, SalesInvoiceService invoices,
            AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.invoices = invoices;
        this.audit = audit;
    }

    public record UsageBilling(UUID id, LocalDate periodStart, LocalDate periodEnd, String metric,
            BigDecimal quantity, BigDecimal included, BigDecimal rate, BigDecimal amount, UUID invoiceId,
            String invoiceNumber, String invoiceStatus) {
    }

    /** A period not yet billed: ended (ready to bill) or still running (usage so far). */
    public record UsagePeriod(UUID contractId, String contractNumber, String customerName, String contractStatus,
            String metric, LocalDate periodStart, LocalDate periodEnd, boolean ended, BigDecimal quantity,
            BigDecimal included, BigDecimal rate, BigDecimal billable, BigDecimal amount) {
    }

    public record RunRequest(@NotNull UUID entityId, LocalDate asOf, LocalDate invoiceDate) {
    }

    public record Invoiced(UUID contractId, String contractNumber, String customerName, UUID invoiceId,
            String invoiceNumber, int periods, BigDecimal amount) {
    }

    public record RunResult(List<Invoiced> invoiced, int periodsWithinAllowance, List<String> skipped) {
    }

    record Metered(UUID id, UUID legalEntityId, String number, UUID customerId, String customerName, String title,
            UUID businessLineId, LocalDate startDate, LocalDate endDate, String frequency, String taxCode,
            String status, String usageMetric, BigDecimal usageIncluded, BigDecimal usageRate, int assetCount) {
    }

    private static final String METERED_SQL = """
            SELECT c.id, c.legal_entity_id, c.number, c.customer_id, cu.name AS customer_name, c.title,
                   c.business_line_id, c.start_date, c.end_date, c.frequency, c.tax_code, c.status, c.usage_metric,
                   c.usage_included, c.usage_rate,
                   (SELECT count(*) FROM service_contract_assets ca WHERE ca.contract_id = c.id) AS asset_count
            FROM service_contracts c JOIN customers cu ON cu.id = c.customer_id
            """;

    static List<UsageBilling> billings(JdbcClient jdbc, UUID contractId) {
        return jdbc.sql("""
                SELECT b.id, b.period_start, b.period_end, b.metric, b.quantity, b.included, b.rate, b.amount,
                       b.invoice_id, si.number AS invoice_number, si.status AS invoice_status
                FROM service_contract_usage_billings b LEFT JOIN sales_invoices si ON si.id = b.invoice_id
                WHERE b.contract_id = :id ORDER BY b.period_start DESC
                """)
                .param("id", contractId)
                .query(UsageBilling.class)
                .list();
    }

    /** Usage not yet billed on metered contracts, by period, up to the date (today unless set). */
    @GetMapping
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<UsagePeriod> unbilled(@RequestParam UUID entityId, @RequestParam(required = false) LocalDate asOf) {
        entities.require(entityId);
        LocalDate date = asOf == null ? LocalDate.now(FieldController.NAIROBI) : asOf;
        List<UsagePeriod> out = new ArrayList<>();
        for (Metered c : metered(entityId)) {
            out.addAll(periods(c, date, false));
        }
        return out;
    }

    /**
     * Bills the usage of every period that ended before the date and has not been billed: one
     * draft invoice per contract, with a line for each period over its allowance. Suspended
     * contracts are skipped.
     */
    @PostMapping("/run")
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public RunResult run(@Valid @RequestBody RunRequest r) {
        var entity = entities.require(r.entityId());
        LocalDate asOf = r.asOf() == null ? LocalDate.now(FieldController.NAIROBI) : r.asOf();
        List<Invoiced> done = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        int within = 0;
        for (Metered listed : metered(r.entityId())) {
            Metered c = lock(listed.id());
            if (c.status().equals("SUSPENDED")) {
                skipped.add(c.number() + " is suspended");
                continue;
            }
            List<UsagePeriod> due = periods(c, asOf, true);
            if (due.isEmpty()) {
                continue;
            }
            List<DocumentMath.LineInput> lines = new ArrayList<>();
            BigDecimal total = BigDecimal.ZERO;
            for (UsagePeriod p : due) {
                if (p.amount().signum() > 0) {
                    lines.add(new DocumentMath.LineInput(null, c.title() + " (" + c.number() + ") usage, "
                            + p.periodStart() + " to " + p.periodEnd() + ": " + plain(p.quantity()) + " "
                            + c.usageMetric() + ", " + plain(p.included()) + " included",
                            p.billable(), p.rate(), BigDecimal.ZERO, c.taxCode(), null, null));
                    total = total.add(p.amount());
                }
            }
            UUID invoiceId = null;
            String invoiceNumber = null;
            if (!lines.isEmpty()) {
                invoiceId = invoices.createDraft(new SalesInvoiceService.InvoiceInput(c.legalEntityId(),
                        c.customerId(), r.invoiceDate(), null, entity.baseCurrency(), BigDecimal.ONE,
                        c.number() + " usage · " + due.getFirst().periodStart() + " to " + due.getLast().periodEnd(),
                        null, c.businessLineId(), lines));
                invoiceNumber = jdbc.sql("SELECT number FROM sales_invoices WHERE id = :id").param("id", invoiceId)
                        .query(String.class).single();
            }
            for (UsagePeriod p : due) {
                boolean charged = p.amount().signum() > 0;
                if (!charged) {
                    within++;
                }
                jdbc.sql("""
                        INSERT INTO service_contract_usage_billings (tenant_id, legal_entity_id, contract_id, invoice_id,
                            period_start, period_end, metric, quantity, included, rate, amount, created_by)
                        VALUES (:tenant, :entity, :contract, :invoice, :from, :to, :metric, :qty, :included, :rate,
                            :amount, :user)
                        ON CONFLICT (contract_id, period_start) DO UPDATE SET invoice_id = EXCLUDED.invoice_id,
                            period_end = EXCLUDED.period_end, metric = EXCLUDED.metric, quantity = EXCLUDED.quantity,
                            included = EXCLUDED.included, rate = EXCLUDED.rate, amount = EXCLUDED.amount,
                            created_by = EXCLUDED.created_by, created_at = now()
                        """)
                        .param("tenant", TenantContext.require())
                        .param("entity", c.legalEntityId())
                        .param("contract", c.id())
                        .param("invoice", charged ? invoiceId : null)
                        .param("from", p.periodStart())
                        .param("to", p.periodEnd())
                        .param("metric", c.usageMetric())
                        .param("qty", p.quantity())
                        .param("included", p.included())
                        .param("rate", p.rate())
                        .param("amount", p.amount())
                        .param("user", AuthenticatedUser.userIdOrNull())
                        .update();
            }
            audit.record(AuthenticatedUser.userIdOrNull(), "SERVICE_CONTRACT_USAGE_BILLED", "service_contract",
                    c.id(), Map.of("number", c.number(), "periods", due.size(),
                            "invoice", invoiceId == null ? "none" : invoiceId.toString()));
            if (invoiceId != null) {
                done.add(new Invoiced(c.id(), c.number(), c.customerName(), invoiceId, invoiceNumber,
                        lines.size(), total));
            }
        }
        return new RunResult(done, within, skipped);
    }

    private List<Metered> metered(UUID entityId) {
        return jdbc.sql(METERED_SQL + """
                WHERE c.legal_entity_id = :e AND c.usage_metric IS NOT NULL AND c.status <> 'CANCELLED'
                ORDER BY c.number
                """).param("e", entityId).query(Metered.class).list();
    }

    private Metered lock(UUID id) {
        jdbc.sql("SELECT id FROM service_contracts WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class)
                .single();
        return jdbc.sql(METERED_SQL + " WHERE c.id = :id").param("id", id).query(Metered.class).single();
    }

    /**
     * The contract's periods that have started by the date and are not billed, from the first
     * period with usage. With endedOnly, only those that ended before the date.
     */
    private List<UsagePeriod> periods(Metered c, LocalDate asOf, boolean endedOnly) {
        OffsetDateTime first = jdbc.sql("""
                SELECT min(e.occurred_at) FROM device_events e
                WHERE e.kind = 'USAGE' AND e.metric = :m
                  AND e.asset_id IN (SELECT asset_id FROM service_contract_assets WHERE contract_id = :c)
                """).param("m", c.usageMetric()).param("c", c.id()).query(OffsetDateTime.class).optional()
                .orElse(null);
        if (first == null) {
            return List.of();
        }
        LocalDate firstDay = first.atZoneSameInstant(FieldController.NAIROBI).toLocalDate();
        Set<LocalDate> billed = Set.copyOf(jdbc.sql(
                "SELECT b.period_start FROM service_contract_usage_billings b WHERE b.contract_id = :c AND " + LIVE)
                .param("c", c.id()).query(LocalDate.class).list());
        List<UsagePeriod> out = new ArrayList<>();
        LocalDate last = null;
        ContractPeriods.Period p;
        int guard = 0;
        while ((p = ContractPeriods.next(c.startDate(), c.endDate(), c.frequency(), BigDecimal.ZERO, last)) != null
                && !p.start().isAfter(asOf) && guard++ < 600) {
            last = p.end();
            boolean ended = p.end().isBefore(asOf);
            if (p.end().isBefore(firstDay) || billed.contains(p.start()) || (endedOnly && !ended)) {
                continue;
            }
            BigDecimal qty = jdbc.sql("""
                    SELECT coalesce(sum(e.value), 0) FROM device_events e
                    WHERE e.kind = 'USAGE' AND e.metric = :m
                      AND e.asset_id IN (SELECT asset_id FROM service_contract_assets WHERE contract_id = :c)
                      AND e.occurred_at >= :from AND e.occurred_at < :to
                    """)
                    .param("m", c.usageMetric())
                    .param("c", c.id())
                    .param("from", p.start().atStartOfDay(FieldController.NAIROBI).toOffsetDateTime())
                    .param("to", p.end().plusDays(1).atStartOfDay(FieldController.NAIROBI).toOffsetDateTime())
                    .query(BigDecimal.class)
                    .single();
            BigDecimal billable = qty.subtract(c.usageIncluded()).max(BigDecimal.ZERO);
            BigDecimal amount = Money.of(billable.multiply(c.usageRate()));
            out.add(new UsagePeriod(c.id(), c.number(), c.customerName(), c.status(), c.usageMetric(), p.start(),
                    p.end(), ended, qty, c.usageIncluded(), c.usageRate(), billable, amount));
        }
        return out;
    }

    private static String plain(BigDecimal n) {
        return n.stripTrailingZeros().toPlainString();
    }
}
