package ke.nexusprism.erp.revenue;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.accounting.AccountRepository;
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.documents.BusinessLines;
import ke.nexusprism.erp.entities.LegalEntityRepository;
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
 * IFRS 15 revenue: arrangements that bundle several promises for one price, the schedules that
 * recognise deferred income, and the monthly recognition run.
 */
@RestController
@RequestMapping("/api/v1/revenue")
public class RevenueController {

    static final String READ = "hasAuthority('sales.read') or hasAuthority('accounting.read')";

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AccountRepository accounts;
    private final SequenceService sequences;
    private final RevenueService revenue;
    private final AuditService audit;

    public RevenueController(JdbcClient jdbc, LegalEntityRepository entities, AccountRepository accounts,
            SequenceService sequences, RevenueService revenue, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.accounts = accounts;
        this.sequences = sequences;
        this.revenue = revenue;
        this.audit = audit;
    }

    // ---- records ---------------------------------------------------------------------------

    public record ObligationInput(@NotBlank String description, @NotNull BigDecimal standalonePrice,
            @NotBlank String pattern, LocalDate startDate, LocalDate endDate, UUID incomeAccountId,
            UUID businessLineId) {
    }

    public record ArrangementRequest(@NotNull UUID entityId, @NotNull UUID customerId, @NotBlank String title,
            @NotNull BigDecimal transactionPrice, LocalDate contractDate, String notes,
            @NotNull List<@Valid ObligationInput> obligations) {
    }

    public record Arrangement(UUID id, UUID legalEntityId, String number, UUID customerId, String customerName,
            String title, BigDecimal transactionPrice, LocalDate contractDate, String status, String notes,
            BigDecimal billed, BigDecimal recognised, BigDecimal contractAsset, BigDecimal contractLiability) {
    }

    public record Obligation(UUID id, int lineNo, String description, BigDecimal standalonePrice,
            BigDecimal allocatedPrice, String pattern, LocalDate startDate, LocalDate endDate, LocalDate satisfiedOn,
            UUID incomeAccountId, String incomeAccountCode, String incomeAccountName, UUID businessLineId,
            String businessLineName, BigDecimal recognised) {
    }

    public record InvoiceRef(UUID id, String number, String kind, String status, LocalDate invoiceDate,
            BigDecimal subtotal) {
    }

    public record ArrangementDetail(Arrangement arrangement, List<Obligation> obligations, List<InvoiceRef> invoices) {
    }

    public record SatisfyRequest(@NotNull LocalDate date) {
    }

    public record Schedule(UUID id, String source, UUID invoiceId, String invoiceNumber, UUID arrangementId,
            String arrangementNumber, String customerName, String description, String incomeAccountCode,
            BigDecimal amount, LocalDate startDate, LocalDate endDate, BigDecimal recognised, BigDecimal remaining) {
    }

    public record Month(LocalDate month, BigDecimal amount) {
    }

    public record Position(BigDecimal deferredRevenueBalance, BigDecimal unrecognisedOnInvoices,
            BigDecimal contractLiabilities, BigDecimal contractAssets, BigDecimal dueNow, List<Month> toCome) {
    }

    public record RecogniseRequest(@NotNull UUID entityId, LocalDate upTo) {
    }

    // ---- arrangements ----------------------------------------------------------------------

    private static final String ARRANGEMENT_SQL = """
            SELECT a.id, a.legal_entity_id, a.number, a.customer_id, c.name AS customer_name, a.title,
                   a.transaction_price, a.contract_date, a.status, a.notes, x.billed, x.recognised,
                   greatest(x.recognised - x.billed, 0) AS contract_asset,
                   greatest(x.billed - x.recognised, 0) AS contract_liability
            FROM revenue_arrangements a
            JOIN customers c ON c.id = a.customer_id
            CROSS JOIN LATERAL (SELECT
                coalesce((SELECT sum(CASE WHEN i.kind = 'CREDIT_NOTE' THEN -i.subtotal ELSE i.subtotal END)
                          FROM sales_invoices i WHERE i.revenue_arrangement_id = a.id AND i.status = 'POSTED'), 0)
                    AS billed,
                coalesce((SELECT sum(l.amount) FROM revenue_schedule_lines l
                          JOIN revenue_schedules s ON s.id = l.schedule_id
                          JOIN performance_obligations o ON o.id = s.obligation_id
                          WHERE o.arrangement_id = a.id AND l.posted_on IS NOT NULL), 0) AS recognised) x
            """;

    @GetMapping("/arrangements")
    @PreAuthorize(READ)
    @Transactional(readOnly = true)
    public List<Arrangement> list(@RequestParam UUID entityId, @RequestParam(required = false) UUID customerId) {
        entities.require(entityId);
        return jdbc.sql(ARRANGEMENT_SQL + """
                WHERE a.legal_entity_id = :e AND (CAST(:c AS uuid) IS NULL OR a.customer_id = :c)
                ORDER BY a.contract_date DESC, a.number DESC
                """).param("e", entityId).param("c", customerId).query(Arrangement.class).list();
    }

    @GetMapping("/arrangements/{id}")
    @PreAuthorize(READ)
    @Transactional(readOnly = true)
    public ArrangementDetail get(@PathVariable UUID id) {
        Arrangement a = find(id);
        List<Obligation> obligations = jdbc.sql("""
                SELECT o.id, o.line_no, o.description, o.standalone_price, o.allocated_price, o.pattern, o.start_date,
                       o.end_date, o.satisfied_on, o.income_account_id, ac.code AS income_account_code,
                       ac.name AS income_account_name, o.business_line_id, bl.name AS business_line_name,
                       coalesce((SELECT sum(l.amount) FROM revenue_schedule_lines l
                                 JOIN revenue_schedules s ON s.id = l.schedule_id
                                 WHERE s.obligation_id = o.id AND l.posted_on IS NOT NULL), 0) AS recognised
                FROM performance_obligations o
                LEFT JOIN accounts ac ON ac.id = o.income_account_id
                LEFT JOIN business_lines bl ON bl.id = o.business_line_id
                WHERE o.arrangement_id = :id ORDER BY o.line_no
                """).param("id", id).query(Obligation.class).list();
        List<InvoiceRef> invoices = jdbc.sql("""
                SELECT id, number, kind, status, invoice_date, subtotal FROM sales_invoices
                WHERE revenue_arrangement_id = :id AND status <> 'CANCELLED' ORDER BY invoice_date, number
                """).param("id", id).query(InvoiceRef.class).list();
        return new ArrangementDetail(a, obligations, invoices);
    }

    @PostMapping("/arrangements")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public ArrangementDetail create(@Valid @RequestBody ArrangementRequest r) {
        entities.require(r.entityId());
        validate(r);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO revenue_arrangements (id, tenant_id, legal_entity_id, number, customer_id, title,
                    transaction_price, contract_date, notes, created_by)
                VALUES (:id, :tenant, :entity, :number, :customer, :title, :price, :date, :notes, :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", r.entityId())
                .param("number", sequences.next(r.entityId(), "RA"))
                .param("customer", r.customerId())
                .param("title", r.title().trim())
                .param("price", r.transactionPrice())
                .param("date", r.contractDate() == null ? LocalDate.now() : r.contractDate())
                .param("notes", blankToNull(r.notes()))
                .param("user", AuthenticatedUser.userId())
                .update();
        insertObligations(id, r);
        audit.record(AuthenticatedUser.userId(), "REVENUE_ARRANGEMENT_CREATED", "revenue_arrangement", id,
                Map.of("number", find(id).number()));
        return get(id);
    }

    @PutMapping("/arrangements/{id}")
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public ArrangementDetail update(@PathVariable UUID id, @Valid @RequestBody ArrangementRequest r) {
        Arrangement a = lock(id);
        if (!a.status().equals("DRAFT")) {
            throw unprocessable(a.number() + " is " + a.status().toLowerCase() + "; only a draft can be changed");
        }
        if (!a.legalEntityId().equals(r.entityId())) {
            throw unprocessable("An arrangement cannot move to another company");
        }
        validate(r);
        boolean invoiced = jdbc.sql("""
                SELECT count(*) > 0 FROM sales_invoices WHERE revenue_arrangement_id = :id AND status <> 'CANCELLED'
                """).param("id", id).query(Boolean.class).single();
        if (invoiced && !a.customerId().equals(r.customerId())) {
            throw unprocessable("Invoices are linked to " + a.number() + ", so the customer stays as it is");
        }
        jdbc.sql("""
                UPDATE revenue_arrangements SET customer_id = :customer, title = :title, transaction_price = :price,
                       contract_date = :date, notes = :notes
                WHERE id = :id
                """)
                .param("customer", r.customerId())
                .param("title", r.title().trim())
                .param("price", r.transactionPrice())
                .param("date", r.contractDate() == null ? a.contractDate() : r.contractDate())
                .param("notes", blankToNull(r.notes()))
                .param("id", id)
                .update();
        jdbc.sql("DELETE FROM performance_obligations WHERE arrangement_id = :id").param("id", id).update();
        insertObligations(id, r);
        return get(id);
    }

    /**
     * Shares the price out over the obligations by standalone selling price and starts
     * recognising: obligations delivered over time get their monthly schedule now; those
     * satisfied at a point in time wait until they are marked satisfied.
     */
    @PostMapping("/arrangements/{id}/activate")
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public ArrangementDetail activate(@PathVariable UUID id) {
        Arrangement a = lock(id);
        if (!a.status().equals("DRAFT")) {
            throw unprocessable(a.number() + " is already " + a.status().toLowerCase());
        }
        List<Obligation> obligations = get(id).obligations();
        List<BigDecimal> shares = RevenueService.allocate(a.transactionPrice(),
                obligations.stream().map(Obligation::standalonePrice).toList());
        UUID defaultIncome = revenue.defaultIncome(a.legalEntityId());
        revenue.deferredAccount(a.legalEntityId());
        for (int i = 0; i < obligations.size(); i++) {
            Obligation o = obligations.get(i);
            jdbc.sql("UPDATE performance_obligations SET allocated_price = :p WHERE id = :id")
                    .param("p", shares.get(i)).param("id", o.id()).update();
            if (o.pattern().equals("OVER_TIME")) {
                revenue.schedule(a.legalEntityId(), a.customerId(), null, null, o.id(),
                        a.number() + " · " + o.description(),
                        o.incomeAccountId() != null ? o.incomeAccountId() : defaultIncome, o.businessLineId(),
                        shares.get(i), o.startDate(), o.endDate());
            }
        }
        jdbc.sql("""
                UPDATE revenue_arrangements SET status = 'ACTIVE', activated_at = now(), activated_by = :user
                WHERE id = :id
                """).param("user", AuthenticatedUser.userId()).param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "REVENUE_ARRANGEMENT_ACTIVATED", "revenue_arrangement", id,
                Map.of("number", a.number(), "price", a.transactionPrice().toPlainString()));
        return get(id);
    }

    /** Marks a point-in-time obligation as delivered; its share is recognised on that date. */
    @PostMapping("/arrangements/{id}/obligations/{obligationId}/satisfy")
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public ArrangementDetail satisfy(@PathVariable UUID id, @PathVariable UUID obligationId,
            @Valid @RequestBody SatisfyRequest r) {
        Arrangement a = lock(id);
        if (!a.status().equals("ACTIVE")) {
            throw unprocessable("Activate " + a.number() + " first");
        }
        Obligation o = get(id).obligations().stream().filter(x -> x.id().equals(obligationId)).findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Obligation not found"));
        if (!o.pattern().equals("POINT_IN_TIME")) {
            throw unprocessable("“" + o.description() + "” is recognised over its period, not on one date");
        }
        if (o.satisfiedOn() != null) {
            throw unprocessable("“" + o.description() + "” was already delivered on " + o.satisfiedOn());
        }
        if (r.date().isAfter(LocalDate.now().plusDays(1))) {
            throw unprocessable("It cannot be delivered in the future");
        }
        jdbc.sql("UPDATE performance_obligations SET satisfied_on = :d WHERE id = :id")
                .param("d", r.date()).param("id", obligationId).update();
        revenue.schedule(a.legalEntityId(), a.customerId(), null, null, o.id(), a.number() + " · " + o.description(),
                o.incomeAccountId() != null ? o.incomeAccountId() : revenue.defaultIncome(a.legalEntityId()),
                o.businessLineId(), o.allocatedPrice(), r.date(), r.date());
        audit.record(AuthenticatedUser.userId(), "PERFORMANCE_OBLIGATION_SATISFIED", "revenue_arrangement", id,
                Map.of("number", a.number(), "obligation", o.description(), "date", r.date().toString()));
        return get(id);
    }

    /**
     * Cancels an arrangement that has nothing invoiced or recognised; its schedules go. Draft
     * invoices linked to it are unlinked.
     */
    @PostMapping("/arrangements/{id}/cancel")
    @PreAuthorize("hasAuthority('sales.manage')")
    @Transactional
    public ArrangementDetail cancel(@PathVariable UUID id) {
        Arrangement a = lock(id);
        if (a.status().equals("CANCELLED")) {
            throw unprocessable(a.number() + " is already cancelled");
        }
        boolean posted = jdbc.sql("""
                SELECT count(*) > 0 FROM sales_invoices WHERE revenue_arrangement_id = :id AND status = 'POSTED'
                """).param("id", id).query(Boolean.class).single();
        if (posted || a.recognised().signum() != 0) {
            throw unprocessable(a.number() + " has been invoiced or recognised; credit the invoices instead");
        }
        jdbc.sql("""
                DELETE FROM revenue_schedule_lines WHERE schedule_id IN (
                    SELECT s.id FROM revenue_schedules s JOIN performance_obligations o ON o.id = s.obligation_id
                    WHERE o.arrangement_id = :id)
                """).param("id", id).update();
        jdbc.sql("""
                DELETE FROM revenue_schedules WHERE obligation_id IN (
                    SELECT id FROM performance_obligations WHERE arrangement_id = :id)
                """).param("id", id).update();
        jdbc.sql("UPDATE sales_invoices SET revenue_arrangement_id = NULL WHERE revenue_arrangement_id = :id")
                .param("id", id).update();
        jdbc.sql("UPDATE revenue_arrangements SET status = 'CANCELLED' WHERE id = :id").param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "REVENUE_ARRANGEMENT_CANCELLED", "revenue_arrangement", id,
                Map.of("number", a.number()));
        return get(id);
    }

    // ---- schedules, position and the run ------------------------------------------------------

    @GetMapping("/schedules")
    @PreAuthorize(READ)
    @Transactional(readOnly = true)
    public List<Schedule> schedules(@RequestParam UUID entityId, @RequestParam(defaultValue = "true") boolean open) {
        entities.require(entityId);
        return jdbc.sql("""
                SELECT * FROM (
                  SELECT s.id, s.source, s.invoice_id, i.number AS invoice_number, o.arrangement_id,
                         ra.number AS arrangement_number, c.name AS customer_name, s.description,
                         ac.code AS income_account_code, s.amount, s.start_date, s.end_date,
                         coalesce(sum(l.amount) FILTER (WHERE l.posted_on IS NOT NULL), 0) AS recognised,
                         coalesce(sum(l.amount) FILTER (WHERE l.posted_on IS NULL), 0) AS remaining
                  FROM revenue_schedules s
                  JOIN customers c ON c.id = s.customer_id
                  JOIN accounts ac ON ac.id = s.income_account_id
                  LEFT JOIN sales_invoices i ON i.id = s.invoice_id
                  LEFT JOIN performance_obligations o ON o.id = s.obligation_id
                  LEFT JOIN revenue_arrangements ra ON ra.id = o.arrangement_id
                  LEFT JOIN revenue_schedule_lines l ON l.schedule_id = s.id
                  WHERE s.legal_entity_id = :e
                  GROUP BY s.id, i.number, o.arrangement_id, ra.number, c.name, ac.code) x
                WHERE NOT :open OR x.remaining <> 0
                ORDER BY x.start_date, x.description
                LIMIT 1000
                """).param("e", entityId).param("open", open).query(Schedule.class).list();
    }

    /**
     * Deferred revenue at a glance: the ledger balance, what is still to be recognised (due now,
     * and month by month after), and the contract assets and liabilities of arrangements.
     */
    @GetMapping("/position")
    @PreAuthorize(READ)
    @Transactional(readOnly = true)
    public Position position(@RequestParam UUID entityId, @RequestParam(required = false) LocalDate asOf) {
        entities.require(entityId);
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        UUID deferred = revenue.deferredAccount(entityId);
        BigDecimal balance = jdbc.sql("""
                SELECT coalesce(sum(credit - debit), 0) FROM journal_lines WHERE account_id = :a
                """).param("a", deferred).query(BigDecimal.class).single();
        BigDecimal onInvoices = jdbc.sql("""
                SELECT coalesce(sum(l.amount), 0) FROM revenue_schedule_lines l
                JOIN revenue_schedules s ON s.id = l.schedule_id
                WHERE s.legal_entity_id = :e AND s.source = 'INVOICE_LINE' AND l.posted_on IS NULL
                """).param("e", entityId).query(BigDecimal.class).single();
        List<Arrangement> active = list(entityId, null).stream().filter(a -> !a.status().equals("CANCELLED")).toList();
        BigDecimal liabilities = active.stream().map(Arrangement::contractLiability).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal assets = active.stream().map(Arrangement::contractAsset).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal dueNow = jdbc.sql("""
                SELECT coalesce(sum(amount), 0) FROM revenue_schedule_lines
                WHERE legal_entity_id = :e AND posted_on IS NULL AND recognize_on <= :d
                """).param("e", entityId).param("d", date).query(BigDecimal.class).single();
        List<Month> toCome = jdbc.sql("""
                SELECT date_trunc('month', recognize_on)::date AS month, sum(amount) AS amount
                FROM revenue_schedule_lines
                WHERE legal_entity_id = :e AND posted_on IS NULL AND recognize_on > :d
                GROUP BY 1 ORDER BY 1 LIMIT 120
                """).param("e", entityId).param("d", date).query(Month.class).list();
        return new Position(balance, onInvoices, liabilities, assets, dueNow, toCome);
    }

    /** Posts the revenue due up to the date (today unless given) from deferred revenue to income. */
    @PostMapping("/recognise")
    @PreAuthorize("hasAuthority('accounting.post')")
    @Transactional
    public RevenueService.RunResult recognise(@Valid @RequestBody RecogniseRequest r) {
        entities.require(r.entityId());
        LocalDate upTo = r.upTo() == null ? LocalDate.now() : r.upTo();
        if (upTo.isAfter(LocalDate.now().plusDays(1))) {
            throw unprocessable("Revenue cannot be recognised ahead of time");
        }
        var result = revenue.recognise(r.entityId(), upTo);
        audit.record(AuthenticatedUser.userId(), "REVENUE_RECOGNISED", "legal_entity", r.entityId(),
                Map.of("upTo", upTo.toString(), "amount", result.recognised().toPlainString(),
                        "journals", result.journals().size()));
        return result;
    }

    // ---- helpers ---------------------------------------------------------------------------

    private Arrangement find(UUID id) {
        return jdbc.sql(ARRANGEMENT_SQL + " WHERE a.id = :id").param("id", id).query(Arrangement.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Revenue arrangement not found"));
    }

    private Arrangement lock(UUID id) {
        jdbc.sql("SELECT id FROM revenue_arrangements WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class)
                .optional().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Revenue arrangement not found"));
        return find(id);
    }

    private void validate(ArrangementRequest r) {
        Boolean active = jdbc.sql("SELECT is_active FROM customers WHERE id = :id").param("id", r.customerId())
                .query(Boolean.class).optional().orElseThrow(() -> unprocessable("Choose a customer"));
        if (!active) {
            throw unprocessable("That customer is inactive");
        }
        if (r.transactionPrice().signum() < 0 || r.transactionPrice().scale() > 2) {
            throw unprocessable("The price must be zero or more, in cents");
        }
        if (r.obligations().isEmpty() || r.obligations().size() > 50) {
            throw unprocessable("List between 1 and 50 things promised to the customer");
        }
        int n = 1;
        BigDecimal total = BigDecimal.ZERO;
        for (ObligationInput o : r.obligations()) {
            String at = "Obligation " + n++ + ": ";
            if (o.standalonePrice().signum() < 0) {
                throw unprocessable(at + "the standalone selling price cannot be negative");
            }
            total = total.add(o.standalonePrice());
            switch (o.pattern()) {
                case "OVER_TIME" -> {
                    if (o.startDate() == null || o.endDate() == null || o.endDate().isBefore(o.startDate())) {
                        throw unprocessable(at + "give the period it is delivered over");
                    }
                    if (o.endDate().isAfter(o.startDate().plusYears(10))) {
                        throw unprocessable(at + "the period can be at most 10 years");
                    }
                }
                case "POINT_IN_TIME" -> {
                    if (o.startDate() != null || o.endDate() != null) {
                        throw unprocessable(at + "something delivered at a point in time has no period");
                    }
                }
                default -> throw unprocessable(at + "choose over time or at a point in time");
            }
            if (o.incomeAccountId() != null) {
                var account = accounts.requireActiveInEntity(o.incomeAccountId(), r.entityId());
                if (!account.type().equals("INCOME")) {
                    throw unprocessable(at + "account " + account.code() + " is not an income account");
                }
            }
            BusinessLines.requireActive(jdbc, o.businessLineId());
        }
        if (total.signum() <= 0) {
            throw unprocessable("Give at least one obligation a standalone selling price");
        }
    }

    private void insertObligations(UUID arrangementId, ArrangementRequest r) {
        int n = 1;
        for (ObligationInput o : r.obligations()) {
            jdbc.sql("""
                    INSERT INTO performance_obligations (tenant_id, legal_entity_id, arrangement_id, line_no, description,
                        standalone_price, pattern, start_date, end_date, income_account_id, business_line_id)
                    VALUES (:tenant, :entity, :arrangement, :n, :description, :ssp, :pattern, :start, :end, :account,
                        :businessLine)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", r.entityId())
                    .param("arrangement", arrangementId)
                    .param("n", n++)
                    .param("description", o.description().trim())
                    .param("ssp", o.standalonePrice())
                    .param("pattern", o.pattern())
                    .param("start", o.startDate())
                    .param("end", o.endDate())
                    .param("account", o.incomeAccountId())
                    .param("businessLine", o.businessLineId())
                    .update();
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
