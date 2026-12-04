package ke.nexusprism.erp.service;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.documents.DocumentMath;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.sales.SalesInvoiceService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * Service contracts: AMC, support, SaaS, hardware as a service and extended warranty. A contract
 * covers some of a customer's assets, sets the helpdesk's response and resolution times, and is
 * billed every period as a draft sales invoice.
 */
@RestController
@RequestMapping("/api/v1/service/contracts")
public class ContractController {

    static final List<String> KINDS = List.of("AMC", "SUPPORT", "SAAS", "HAAS", "WARRANTY");
    static final List<String> FREQUENCIES = List.of("MONTHLY", "QUARTERLY", "SEMI_ANNUALLY", "ANNUALLY");

    /** A billing counts unless its invoice was a draft that has since been cancelled. */
    private static final String LIVE_BILLING = """
            EXISTS (SELECT 1 FROM sales_invoices si WHERE si.id = b.invoice_id AND si.status <> 'CANCELLED')""";

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final SequenceService sequences;
    private final SalesInvoiceService invoices;
    private final AssetController assets;
    private final AuditService audit;

    public ContractController(JdbcClient jdbc, LegalEntityRepository entities, SequenceService sequences,
            SalesInvoiceService invoices, AssetController assets, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.sequences = sequences;
        this.invoices = invoices;
        this.assets = assets;
        this.audit = audit;
    }

    /** Hours to respond and resolve, by priority. */
    public record Sla(int responseCritical, int resolveCritical, int responseHigh, int resolveHigh, int responseNormal,
            int resolveNormal, int responseLow, int resolveLow) {
    }

    record Row(UUID id, UUID legalEntityId, String number, UUID customerId, String customerName, String title,
            String kind, UUID businessLineId, String businessLineName, UUID projectId, String projectNumber,
            LocalDate startDate, LocalDate endDate, BigDecimal amount, String taxCode, String frequency,
            String coverage, int responseCritical, int resolveCritical, int responseHigh, int resolveHigh,
            int responseNormal, int resolveNormal, int responseLow, int resolveLow, int pmVisitsPerYear,
            String status, String state, boolean endsSoon, UUID renewedFromId, String renewedFromNumber,
            String renewedToNumber, String notes, int assetCount, BigDecimal invoicedToDate,
            LocalDate lastInvoicedEnd, String usageMetric, BigDecimal usageIncluded, BigDecimal usageRate) {
    }

    public record Contract(UUID id, UUID legalEntityId, String number, UUID customerId, String customerName,
            String title, String kind, UUID businessLineId, String businessLineName, UUID projectId,
            String projectNumber, LocalDate startDate, LocalDate endDate, BigDecimal amount, String taxCode,
            String frequency, BigDecimal annualValue, String coverage, Sla sla, int pmVisitsPerYear, String status,
            String state, boolean endsSoon, UUID renewedFromId, String renewedFromNumber, String renewedToNumber,
            String notes, int assetCount, BigDecimal invoicedToDate, LocalDate nextPeriodStart,
            LocalDate nextPeriodEnd, BigDecimal nextPeriodAmount, String usageMetric, BigDecimal usageIncluded,
            BigDecimal usageRate) {
    }

    public record Billing(UUID id, UUID invoiceId, String invoiceNumber, String invoiceStatus, LocalDate invoiceDate,
            LocalDate periodStart, LocalDate periodEnd, BigDecimal amount) {
    }

    public record ContractDetail(Contract contract, List<AssetController.Asset> assets, List<Billing> billings,
            List<UsageController.UsageBilling> usageBillings) {
    }

    public record ContractRequest(@NotNull UUID entityId, @NotNull UUID customerId, @NotBlank String title,
            String kind, UUID businessLineId, UUID projectId, @NotNull LocalDate startDate, LocalDate endDate,
            @NotNull BigDecimal amount, String taxCode, String frequency, String coverage, Sla sla,
            Integer pmVisitsPerYear, String notes, List<UUID> assetIds, String usageMetric,
            BigDecimal usageIncluded, BigDecimal usageRate) {
    }

    public record AssetsRequest(List<UUID> assetIds) {
    }

    public record StatusRequest(@NotBlank String status) {
    }

    public record RenewRequest(LocalDate startDate, LocalDate endDate, BigDecimal amount) {
    }

    public record InvoiceRequest(LocalDate invoiceDate) {
    }

    public record RunRequest(@NotNull UUID entityId, LocalDate asOf, LocalDate invoiceDate) {
    }

    public record Invoiced(UUID contractId, String contractNumber, String customerName, UUID invoiceId,
            String invoiceNumber, int periods, LocalDate periodStart, LocalDate periodEnd, BigDecimal amount) {
    }

    public record RunResult(List<Invoiced> invoiced, List<String> skipped) {
    }

    private static final String SELECT_SQL = """
            SELECT c.id, c.legal_entity_id, c.number, c.customer_id, cu.name AS customer_name, c.title, c.kind,
                   c.business_line_id, bl.name AS business_line_name, c.project_id, p.number AS project_number,
                   c.start_date, c.end_date, c.amount, c.tax_code, c.frequency, c.coverage, c.response_critical,
                   c.resolve_critical, c.response_high, c.resolve_high, c.response_normal, c.resolve_normal,
                   c.response_low, c.resolve_low, c.pm_visits_per_year, c.status,
                   CASE WHEN c.status <> 'ACTIVE' THEN c.status
                        WHEN c.start_date > current_date THEN 'NOT_STARTED'
                        WHEN c.end_date < current_date THEN 'ENDED'
                        ELSE 'ACTIVE' END AS state,
                   coalesce(c.status = 'ACTIVE' AND c.end_date BETWEEN current_date AND current_date + 60, false) AS ends_soon,
                   c.renewed_from_id, rf.number AS renewed_from_number,
                   (SELECT min(n.number) FROM service_contracts n WHERE n.renewed_from_id = c.id) AS renewed_to_number,
                   c.notes,
                   (SELECT count(*) FROM service_contract_assets ca WHERE ca.contract_id = c.id) AS asset_count,
                   coalesce((SELECT sum(b.amount) FROM service_contract_billings b WHERE b.contract_id = c.id AND %1$s), 0)
                       AS invoiced_to_date,
                   (SELECT max(b.period_end) FROM service_contract_billings b WHERE b.contract_id = c.id AND %1$s)
                       AS last_invoiced_end,
                   c.usage_metric, c.usage_included, c.usage_rate
            FROM service_contracts c
            JOIN customers cu ON cu.id = c.customer_id
            LEFT JOIN business_lines bl ON bl.id = c.business_line_id
            LEFT JOIN projects p ON p.id = c.project_id
            LEFT JOIN service_contracts rf ON rf.id = c.renewed_from_id
            """.formatted(LIVE_BILLING);

    private static Contract toContract(Row r) {
        ContractPeriods.Period next = r.status().equals("CANCELLED") ? null
                : ContractPeriods.next(r.startDate(), r.endDate(), r.frequency(), r.amount(), r.lastInvoicedEnd());
        BigDecimal annual = r.amount().multiply(BigDecimal.valueOf(12 / ContractPeriods.months(r.frequency())));
        return new Contract(r.id(), r.legalEntityId(), r.number(), r.customerId(), r.customerName(), r.title(),
                r.kind(), r.businessLineId(), r.businessLineName(), r.projectId(), r.projectNumber(), r.startDate(),
                r.endDate(), r.amount(), r.taxCode(), r.frequency(), annual, r.coverage(),
                new Sla(r.responseCritical(), r.resolveCritical(), r.responseHigh(), r.resolveHigh(),
                        r.responseNormal(), r.resolveNormal(), r.responseLow(), r.resolveLow()),
                r.pmVisitsPerYear(), r.status(), r.state(), r.endsSoon(), r.renewedFromId(), r.renewedFromNumber(),
                r.renewedToNumber(), r.notes(), r.assetCount(), r.invoicedToDate(),
                next == null ? null : next.start(), next == null ? null : next.end(),
                next == null ? null : next.amount(), r.usageMetric(), r.usageIncluded(), r.usageRate());
    }

    @GetMapping
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<Contract> list(@RequestParam UUID entityId, @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String state) {
        entities.require(entityId);
        return jdbc.sql("SELECT * FROM (" + SELECT_SQL + """
                    WHERE c.legal_entity_id = :entity AND (CAST(:customer AS uuid) IS NULL OR c.customer_id = :customer)
                ) x WHERE (CAST(:state AS text) IS NULL OR x.state = :state)
                ORDER BY CASE x.state WHEN 'ACTIVE' THEN 0 WHEN 'NOT_STARTED' THEN 1 WHEN 'SUSPENDED' THEN 2 ELSE 3 END,
                         x.end_date NULLS LAST, x.number
                LIMIT 1000
                """)
                .param("entity", entityId)
                .param("customer", customerId)
                .param("state", Svc.blankToNull(state))
                .query(Row.class)
                .list()
                .stream()
                .map(ContractController::toContract)
                .toList();
    }

    Contract find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE c.id = :id").param("id", id).query(Row.class).optional()
                .map(ContractController::toContract)
                .orElseThrow(() -> Svc.notFound("Service contract"));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public ContractDetail get(@PathVariable UUID id) {
        Contract c = find(id);
        List<AssetController.Asset> covered = jdbc.sql(AssetController.SELECT_SQL + """
                 WHERE a.id IN (SELECT asset_id FROM service_contract_assets WHERE contract_id = :id)
                 ORDER BY a.site NULLS FIRST, a.number
                """)
                .param("id", id)
                .query(AssetController.Asset.class)
                .list();
        List<Billing> billings = jdbc.sql("""
                SELECT b.id, b.invoice_id, si.number AS invoice_number, si.status AS invoice_status, si.invoice_date,
                       b.period_start, b.period_end, b.amount
                FROM service_contract_billings b JOIN sales_invoices si ON si.id = b.invoice_id
                WHERE b.contract_id = :id ORDER BY b.period_start DESC, b.created_at DESC
                """)
                .param("id", id)
                .query(Billing.class)
                .list();
        return new ContractDetail(c, covered, billings, UsageController.billings(jdbc, id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public ContractDetail create(@Valid @RequestBody ContractRequest r) {
        entities.require(r.entityId());
        validate(r);
        UUID id = UUID.randomUUID();
        insert(id, r, null);
        setAssets(id, r.entityId(), r.customerId(), r.assetIds());
        audit.record(AuthenticatedUser.userId(), "SERVICE_CONTRACT_CREATED", "service_contract", id,
                Map.of("number", find(id).number()));
        return get(id);
    }

    private void insert(UUID id, ContractRequest r, UUID renewedFrom) {
        jdbc.sql("""
                INSERT INTO service_contracts (id, tenant_id, legal_entity_id, number, customer_id, title, kind,
                    business_line_id, project_id, start_date, end_date, amount, tax_code, frequency, coverage,
                    response_critical, resolve_critical, response_high, resolve_high, response_normal, resolve_normal,
                    response_low, resolve_low, pm_visits_per_year, notes, renewed_from_id, created_by, usage_metric,
                    usage_included, usage_rate)
                VALUES (:id, :tenant, :entity, :number, :customer, :title, :kind, :businessLine, :project, :start, :end,
                    :amount, :tax, :frequency, :coverage, :rc, :xc, :rh, :xh, :rn, :xn, :rl, :xl, :pm, :notes,
                    :renewedFrom, :user, :usageMetric, :usageIncluded, :usageRate)
                """)
                .params(params(r))
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", r.entityId())
                .param("number", sequences.next(r.entityId(), "SC"))
                .param("renewedFrom", renewedFrom)
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
    }

    /**
     * Changes the contract's terms. Once a period has been invoiced, the customer, start date and
     * billing frequency stay as they are; a new fee applies to periods not yet invoiced.
     */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public ContractDetail update(@PathVariable UUID id, @Valid @RequestBody ContractRequest r) {
        Contract c = lock(id);
        validate(r);
        if (hasBillings(id)) {
            if (!c.customerId().equals(r.customerId())) {
                throw Svc.unprocessable("Periods have been invoiced, so the customer stays as it is");
            }
            if (!c.startDate().equals(r.startDate()) || !c.frequency().equals(freq(r))) {
                throw Svc.unprocessable("Periods have been invoiced, so the start date and frequency stay as they are");
            }
        }
        jdbc.sql("""
                UPDATE service_contracts SET customer_id = :customer, title = :title, kind = :kind,
                       business_line_id = :businessLine, project_id = :project, start_date = :start, end_date = :end,
                       amount = :amount, tax_code = :tax, frequency = :frequency, coverage = :coverage,
                       response_critical = :rc, resolve_critical = :xc, response_high = :rh, resolve_high = :xh,
                       response_normal = :rn, resolve_normal = :xn, response_low = :rl, resolve_low = :xl,
                       pm_visits_per_year = :pm, notes = :notes, usage_metric = :usageMetric,
                       usage_included = :usageIncluded, usage_rate = :usageRate
                WHERE id = :id
                """)
                .params(params(r))
                .param("id", id)
                .update();
        if (r.assetIds() != null) {
            setAssets(id, c.legalEntityId(), r.customerId(), r.assetIds());
        }
        audit.record(AuthenticatedUser.userId(), "SERVICE_CONTRACT_UPDATED", "service_contract", id,
                Map.of("number", c.number()));
        return get(id);
    }

    @PutMapping("/{id}/assets")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public ContractDetail assets(@PathVariable UUID id, @RequestBody AssetsRequest r) {
        Contract c = lock(id);
        setAssets(id, c.legalEntityId(), c.customerId(), r.assetIds());
        return get(id);
    }

    /** Suspends, reactivates or cancels a contract. A cancelled contract cannot be reactivated. */
    @PostMapping("/{id}/status")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public ContractDetail status(@PathVariable UUID id, @Valid @RequestBody StatusRequest r) {
        Contract c = lock(id);
        if (!List.of("ACTIVE", "SUSPENDED", "CANCELLED").contains(r.status())) {
            throw Svc.unprocessable("Choose active, suspended or cancelled");
        }
        if (c.status().equals("CANCELLED")) {
            throw Svc.unprocessable(c.number() + " has been cancelled. Renew it to start again");
        }
        jdbc.sql("UPDATE service_contracts SET status = :status WHERE id = :id")
                .param("status", r.status())
                .param("id", id)
                .update();
        audit.record(AuthenticatedUser.userId(), "SERVICE_CONTRACT_" + r.status(), "service_contract", id,
                Map.of("number", c.number()));
        return get(id);
    }

    /**
     * Starts the next term: a new contract with the same terms and assets, from the day after this
     * one ends and for the same length unless other dates are given.
     */
    @PostMapping("/{id}/renew")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public ContractDetail renew(@PathVariable UUID id, @RequestBody(required = false) RenewRequest r) {
        Contract c = lock(id);
        if (c.renewedToNumber() != null) {
            throw Svc.unprocessable(c.number() + " has already been renewed as " + c.renewedToNumber());
        }
        LocalDate start = r != null && r.startDate() != null ? r.startDate()
                : c.endDate() != null ? c.endDate().plusDays(1) : null;
        if (start == null) {
            throw Svc.unprocessable(c.number() + " has no end date. Give the new contract's start date");
        }
        LocalDate end = r != null && r.endDate() != null ? r.endDate()
                : c.endDate() == null ? null
                        : start.plus(java.time.Period.between(c.startDate(), c.endDate().plusDays(1))).minusDays(1);
        if (c.endDate() != null && start.isBefore(c.startDate())) {
            throw Svc.unprocessable("The renewal cannot start before the current contract");
        }
        BigDecimal amount = r != null && r.amount() != null ? r.amount() : c.amount();
        List<UUID> assetIds = jdbc.sql("SELECT asset_id FROM service_contract_assets WHERE contract_id = :id")
                .param("id", id).query(UUID.class).list();
        var req = new ContractRequest(c.legalEntityId(), c.customerId(), c.title(), c.kind(), c.businessLineId(),
                c.projectId(), start, end, amount, c.taxCode(), c.frequency(), c.coverage(), c.sla(),
                c.pmVisitsPerYear(), c.notes(), assetIds, c.usageMetric(), c.usageIncluded(), c.usageRate());
        validate(req);
        UUID newId = UUID.randomUUID();
        insert(newId, req, id);
        setAssets(newId, c.legalEntityId(), c.customerId(), assetIds);
        audit.record(AuthenticatedUser.userId(), "SERVICE_CONTRACT_RENEWED", "service_contract", id,
                Map.of("number", c.number(), "renewal", find(newId).number()));
        return get(newId);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public void delete(@PathVariable UUID id) {
        Contract c = lock(id);
        if (hasBillings(id)) {
            throw Svc.unprocessable(c.number() + " has been invoiced. Cancel it instead");
        }
        if (c.renewedToNumber() != null) {
            throw Svc.unprocessable(c.number() + " has been renewed as " + c.renewedToNumber() + ". Cancel it instead");
        }
        if (inUseElsewhere(id)) {
            throw Svc.unprocessable(c.number() + " has service history. Cancel it instead");
        }
        jdbc.sql("DELETE FROM service_contracts WHERE id = :id").param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "SERVICE_CONTRACT_DELETED", "service_contract", id,
                Map.of("number", c.number()));
    }

    /** Whether tickets or other service records point at it. */
    boolean inUseElsewhere(UUID id) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM service_tickets WHERE contract_id = :id)
                    OR EXISTS (SELECT 1 FROM maintenance_plans WHERE contract_id = :id)
                    OR EXISTS (SELECT 1 FROM maintenance_visits WHERE contract_id = :id)
                """).param("id", id).query(Boolean.class).single();
    }

    // ---- billing ---------------------------------------------------------------------------

    /** Invoices the contract's next period not yet invoiced, as a draft for sales to check and post. */
    @PostMapping("/{id}/invoice")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public Invoiced invoice(@PathVariable UUID id, @RequestBody(required = false) InvoiceRequest r) {
        Contract c = lock(id);
        String reason = cannotBill(c);
        if (reason != null) {
            throw Svc.unprocessable(reason);
        }
        if (c.nextPeriodStart() == null) {
            throw Svc.unprocessable("Every period of " + c.number() + " has been invoiced");
        }
        var p = new ContractPeriods.Period(c.nextPeriodStart(), c.nextPeriodEnd(), c.nextPeriodAmount());
        return bill(c, List.of(p), r == null ? null : r.invoiceDate());
    }

    /** Active contracts with a period starting on or before the date that has not been invoiced. */
    @GetMapping("/billing/due")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<Contract> due(@RequestParam UUID entityId, @RequestParam(required = false) LocalDate asOf) {
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        return list(entityId, null, null).stream()
                .filter(c -> cannotBill(c) == null && c.nextPeriodStart() != null
                        && !c.nextPeriodStart().isAfter(date))
                .toList();
    }

    /**
     * Bills every contract that is due: one draft invoice per contract, with a line for each
     * period that has started by the date and not been invoiced. Contracts with a zero fee are
     * skipped. Each period is billed at the start of the period (in advance).
     */
    @PostMapping("/billing/run")
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public RunResult run(@Valid @RequestBody RunRequest r) {
        LocalDate asOf = r.asOf() == null ? LocalDate.now() : r.asOf();
        List<Invoiced> done = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (Contract listed : due(r.entityId(), asOf)) {
            Contract c = lock(listed.id());
            if (c.amount().signum() == 0) {
                skipped.add(c.number() + ": no fee is set");
                continue;
            }
            List<ContractPeriods.Period> periods = new ArrayList<>();
            LocalDate last = c.nextPeriodStart() == null ? null : c.nextPeriodStart().minusDays(1);
            ContractPeriods.Period p;
            while ((p = ContractPeriods.next(c.startDate(), c.endDate(), c.frequency(), c.amount(), last)) != null
                    && !p.start().isAfter(asOf) && periods.size() < 24) {
                periods.add(p);
                last = p.end();
            }
            if (periods.isEmpty()) {
                continue;
            }
            try {
                done.add(bill(c, periods, r.invoiceDate()));
            } catch (ke.nexusprism.erp.web.ApiException e) {
                skipped.add(c.number() + ": " + e.getMessage());
            }
        }
        return new RunResult(done, skipped);
    }

    private Invoiced bill(Contract c, List<ContractPeriods.Period> periods, LocalDate invoiceDate) {
        var entity = entities.require(c.legalEntityId());
        List<DocumentMath.LineInput> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (var p : periods) {
            lines.add(new DocumentMath.LineInput(null, c.title() + " (" + c.number() + "), " + p.start() + " to "
                    + p.end() + (c.assetCount() > 0 ? ", " + c.assetCount() + " assets covered" : ""),
                    BigDecimal.ONE, p.amount(), BigDecimal.ZERO, c.taxCode(), null, null, p.start(), p.end()));
            total = total.add(p.amount());
        }
        LocalDate first = periods.getFirst().start();
        LocalDate last = periods.getLast().end();
        UUID invoiceId = invoices.createDraft(new SalesInvoiceService.InvoiceInput(c.legalEntityId(), c.customerId(),
                invoiceDate, null, entity.baseCurrency(), BigDecimal.ONE,
                c.number() + " · " + first + " to " + last, null, c.businessLineId(), lines));
        for (var p : periods) {
            jdbc.sql("""
                    INSERT INTO service_contract_billings (tenant_id, legal_entity_id, contract_id, invoice_id,
                        period_start, period_end, amount, created_by)
                    VALUES (:tenant, :entity, :contract, :invoice, :from, :to, :amount, :user)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", c.legalEntityId())
                    .param("contract", c.id())
                    .param("invoice", invoiceId)
                    .param("from", p.start())
                    .param("to", p.end())
                    .param("amount", p.amount())
                    .param("user", AuthenticatedUser.userIdOrNull())
                    .update();
        }
        String number = jdbc.sql("SELECT number FROM sales_invoices WHERE id = :id").param("id", invoiceId)
                .query(String.class).single();
        audit.record(AuthenticatedUser.userId(), "SERVICE_CONTRACT_BILLED", "service_contract", c.id(),
                Map.of("number", c.number(), "invoice", invoiceId.toString(), "periods", periods.size()));
        return new Invoiced(c.id(), c.number(), c.customerName(), invoiceId, number, periods.size(), first, last, total);
    }

    private static String cannotBill(Contract c) {
        return switch (c.status()) {
            case "SUSPENDED" -> c.number() + " is suspended";
            case "CANCELLED" -> c.number() + " has been cancelled";
            default -> null;
        };
    }

    // ---- helpers ---------------------------------------------------------------------------

    private Contract lock(UUID id) {
        jdbc.sql("SELECT id FROM service_contracts WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class)
                .optional().orElseThrow(() -> Svc.notFound("Service contract"));
        return find(id);
    }

    private boolean hasBillings(UUID id) {
        return jdbc.sql("SELECT count(*) > 0 FROM service_contract_billings b WHERE b.contract_id = :id AND "
                + LIVE_BILLING).param("id", id).query(Boolean.class).single();
    }

    private void setAssets(UUID contractId, UUID entityId, UUID customerId, List<UUID> assetIds) {
        jdbc.sql("DELETE FROM service_contract_assets WHERE contract_id = :id").param("id", contractId).update();
        for (UUID a : assetIds == null ? List.<UUID>of() : assetIds.stream().distinct().toList()) {
            var asset = assets.find(a);
            if (!asset.legalEntityId().equals(entityId) || !asset.customerId().equals(customerId)) {
                throw Svc.unprocessable(asset.number() + " belongs to another customer or company");
            }
            if (asset.status().equals("RETIRED")) {
                throw Svc.unprocessable(asset.number() + " has been retired");
            }
            jdbc.sql("""
                    INSERT INTO service_contract_assets (contract_id, asset_id, tenant_id, legal_entity_id)
                    VALUES (:contract, :asset, :tenant, :entity)
                    """)
                    .param("contract", contractId)
                    .param("asset", a)
                    .param("tenant", TenantContext.require())
                    .param("entity", entityId)
                    .update();
        }
    }

    private void validate(ContractRequest r) {
        Svc.requireCustomer(jdbc, r.customerId());
        if (r.kind() != null && !KINDS.contains(r.kind())) {
            throw Svc.unprocessable("Unknown contract type " + r.kind());
        }
        if (r.frequency() != null && !FREQUENCIES.contains(r.frequency())) {
            throw Svc.unprocessable("Choose monthly, quarterly, half-yearly or annually");
        }
        if (r.coverage() != null && !List.of("BUSINESS", "ALWAYS").contains(r.coverage())) {
            throw Svc.unprocessable("Choose business hours or 24/7 cover");
        }
        if (r.amount().signum() < 0) {
            throw Svc.unprocessable("The fee cannot be negative");
        }
        if (r.taxCode() != null && !r.taxCode().matches("[A-E]")) {
            throw Svc.unprocessable("Unknown tax code " + r.taxCode());
        }
        if (r.endDate() != null && r.endDate().isBefore(r.startDate())) {
            throw Svc.unprocessable("The end date cannot be before the start date");
        }
        if (r.pmVisitsPerYear() != null && (r.pmVisitsPerYear() < 0 || r.pmVisitsPerYear() > 52)) {
            throw Svc.unprocessable("Preventive maintenance visits must be between 0 and 52 a year");
        }
        Sla s = sla(r);
        int[][] pairs = {{s.responseCritical(), s.resolveCritical()}, {s.responseHigh(), s.resolveHigh()},
                {s.responseNormal(), s.resolveNormal()}, {s.responseLow(), s.resolveLow()}};
        for (int[] p : pairs) {
            if (p[0] <= 0 || p[1] <= 0) {
                throw Svc.unprocessable("Response and resolution times must be at least an hour");
            }
            if (p[0] > p[1]) {
                throw Svc.unprocessable("A response time cannot be longer than its resolution time");
            }
        }
        String metric = Svc.blankToNull(r.usageMetric());
        if (metric != null) {
            if (!metric.matches("^[a-z0-9_.-]{1,40}$")) {
                throw Svc.unprocessable("A usage metric is 1 to 40 lower-case letters, digits or _ . -, as the platform sends it");
            }
            if (r.usageRate() == null || r.usageRate().signum() < 0) {
                throw Svc.unprocessable("Set the price per unit of usage above what is included");
            }
            if (r.usageIncluded() != null && r.usageIncluded().signum() < 0) {
                throw Svc.unprocessable("Included usage cannot be negative");
            }
        }
        if (r.projectId() != null) {
            boolean ok = jdbc.sql("SELECT count(*) > 0 FROM projects WHERE id = :id AND legal_entity_id = :entity")
                    .param("id", r.projectId()).param("entity", r.entityId()).query(Boolean.class).single();
            if (!ok) {
                throw Svc.unprocessable("That project is not in this company");
            }
        }
    }

    static final Sla DEFAULT_SLA = new Sla(2, 8, 4, 24, 8, 72, 24, 168);

    private static Sla sla(ContractRequest r) {
        return r.sla() == null ? DEFAULT_SLA : r.sla();
    }

    private static String freq(ContractRequest r) {
        return r.frequency() == null ? "MONTHLY" : r.frequency();
    }

    private static Map<String, Object> params(ContractRequest r) {
        Sla s = sla(r);
        var m = new HashMap<String, Object>();
        m.put("customer", r.customerId());
        m.put("title", r.title().trim());
        m.put("kind", r.kind() == null ? "AMC" : r.kind());
        m.put("businessLine", r.businessLineId());
        m.put("project", r.projectId());
        m.put("start", r.startDate());
        m.put("end", r.endDate());
        m.put("amount", r.amount());
        m.put("tax", r.taxCode() == null ? "B" : r.taxCode());
        m.put("frequency", freq(r));
        m.put("coverage", r.coverage() == null ? "BUSINESS" : r.coverage());
        m.put("rc", s.responseCritical());
        m.put("xc", s.resolveCritical());
        m.put("rh", s.responseHigh());
        m.put("xh", s.resolveHigh());
        m.put("rn", s.responseNormal());
        m.put("xn", s.resolveNormal());
        m.put("rl", s.responseLow());
        m.put("xl", s.resolveLow());
        m.put("pm", r.pmVisitsPerYear() == null ? 0 : r.pmVisitsPerYear());
        m.put("notes", Svc.blankToNull(r.notes()));
        String metric = Svc.blankToNull(r.usageMetric());
        m.put("usageMetric", metric);
        m.put("usageIncluded", metric == null || r.usageIncluded() == null ? BigDecimal.ZERO : r.usageIncluded());
        m.put("usageRate", metric == null ? null : r.usageRate());
        return m;
    }
}
