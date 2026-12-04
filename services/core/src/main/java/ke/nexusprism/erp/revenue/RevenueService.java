package ke.nexusprism.erp.revenue;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import ke.nexusprism.erp.accounting.AccountRepository;
import ke.nexusprism.erp.accounting.LedgerService;
import ke.nexusprism.erp.accounting.Money;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * IFRS 15 recognition: schedules that spread deferred income over the months a service is
 * delivered (or put it on the day an obligation is satisfied), and the run that posts what is
 * due from deferred revenue to income.
 */
@Service
public class RevenueService {

    public static final String DEFERRED = "DEFERRED_REVENUE";

    private final JdbcClient jdbc;
    private final AccountRepository accounts;
    private final LedgerService ledger;
    private final LegalEntityRepository entities;

    public RevenueService(JdbcClient jdbc, AccountRepository accounts, LedgerService ledger,
            LegalEntityRepository entities) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.ledger = ledger;
        this.entities = entities;
    }

    /** One month's (or part month's) share of a schedule. */
    public record Slice(LocalDate recognizeOn, BigDecimal amount) {
    }

    /**
     * Spreads an amount over the days from {@code from} to {@code to}, one slice per calendar
     * month, ending on the month end or on {@code to}. Each slice is rounded to cents and the
     * last takes the rounding, so the slices add up exactly.
     */
    public static List<Slice> slices(LocalDate from, LocalDate to, BigDecimal amount) {
        long days = from.datesUntil(to.plusDays(1)).count();
        List<Slice> out = new ArrayList<>();
        BigDecimal left = amount;
        LocalDate start = from;
        while (!start.isAfter(to)) {
            LocalDate monthEnd = YearMonth.from(start).atEndOfMonth();
            LocalDate end = monthEnd.isBefore(to) ? monthEnd : to;
            BigDecimal share;
            if (end.equals(to)) {
                share = left;
            } else {
                long n = start.datesUntil(end.plusDays(1)).count();
                share = amount.multiply(BigDecimal.valueOf(n)).divide(BigDecimal.valueOf(days), 2, RoundingMode.HALF_UP);
            }
            out.add(new Slice(end, share));
            left = left.subtract(share);
            start = end.plusDays(1);
        }
        return out;
    }

    /** Shares a price out in proportion to the weights, in cents; the last share takes the rounding. */
    public static List<BigDecimal> allocate(BigDecimal price, List<BigDecimal> weights) {
        BigDecimal total = weights.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.signum() <= 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Give at least one obligation a standalone selling price");
        }
        List<BigDecimal> out = new ArrayList<>();
        BigDecimal left = price;
        for (int i = 0; i < weights.size(); i++) {
            BigDecimal share = i == weights.size() - 1 ? left
                    : price.multiply(weights.get(i)).divide(total, 2, RoundingMode.HALF_UP);
            out.add(share);
            left = left.subtract(share);
        }
        return out;
    }

    public UUID deferredAccount(UUID entityId) {
        return accounts.requireSystem(entityId, DEFERRED).id();
    }

    /** Where income goes when no account is chosen. */
    public UUID defaultIncome(UUID entityId) {
        return accounts.requireSystem(entityId, "SALES").id();
    }

    /**
     * Records a schedule and its monthly slices. {@code obligationId} or the invoice and line
     * number say where it came from.
     */
    public UUID schedule(UUID entityId, UUID customerId, UUID invoiceId, Integer lineNo, UUID obligationId,
            String description, UUID incomeAccountId, UUID businessLineId, BigDecimal amount, LocalDate from,
            LocalDate to) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO revenue_schedules (id, tenant_id, legal_entity_id, source, invoice_id, invoice_line_no,
                    obligation_id, customer_id, description, income_account_id, business_line_id, amount, start_date,
                    end_date)
                VALUES (:id, :tenant, :entity, :source, :invoice, :lineNo, :obligation, :customer, :description,
                    :account, :businessLine, :amount, :from, :to)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", entityId)
                .param("source", obligationId != null ? "OBLIGATION" : "INVOICE_LINE")
                .param("invoice", invoiceId)
                .param("lineNo", lineNo)
                .param("obligation", obligationId)
                .param("customer", customerId)
                .param("description", description)
                .param("account", incomeAccountId)
                .param("businessLine", businessLineId)
                .param("amount", amount)
                .param("from", from)
                .param("to", to)
                .update();
        for (Slice s : slices(from, to, amount)) {
            jdbc.sql("""
                    INSERT INTO revenue_schedule_lines (tenant_id, legal_entity_id, schedule_id, recognize_on, amount)
                    VALUES (:tenant, :entity, :schedule, :on, :amount)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", entityId)
                    .param("schedule", id)
                    .param("on", s.recognizeOn())
                    .param("amount", s.amount())
                    .update();
        }
        return id;
    }

    // ---- recognition run -------------------------------------------------------------------

    public record Posted(String journalNumber, LocalDate date, int lines, BigDecimal amount) {
    }

    public record RunResult(List<Posted> journals, BigDecimal recognised) {
    }

    private record Due(long id, LocalDate recognizeOn, BigDecimal amount, UUID incomeAccountId,
            UUID businessLineId) {
    }

    private record Key(UUID account, UUID businessLine) {
    }

    /**
     * Posts every slice due on or before {@code upTo} that is not yet posted: one journal per
     * month, dated the month end (or {@code upTo} for the month it falls in), from deferred
     * revenue to the income account. A month whose books are locked is posted on the first open
     * day instead.
     */
    public RunResult recognise(UUID entityId, LocalDate upTo) {
        var entity = entities.require(entityId);
        List<Due> due = jdbc.sql("""
                SELECT l.id, l.recognize_on, l.amount, s.income_account_id, s.business_line_id
                FROM revenue_schedule_lines l JOIN revenue_schedules s ON s.id = l.schedule_id
                WHERE l.legal_entity_id = :e AND l.posted_on IS NULL AND l.recognize_on <= :upTo
                ORDER BY l.recognize_on, l.id
                FOR UPDATE OF l
                """)
                .param("e", entityId).param("upTo", upTo).query(Due.class).list();
        UUID deferred = deferredAccount(entityId);
        Map<YearMonth, List<Due>> byMonth = new TreeMap<>();
        for (Due d : due) {
            byMonth.computeIfAbsent(YearMonth.from(d.recognizeOn()), k -> new ArrayList<>()).add(d);
        }
        List<Posted> posted = new ArrayList<>();
        BigDecimal recognised = BigDecimal.ZERO;
        for (var month : byMonth.entrySet()) {
            LocalDate date = month.getKey().atEndOfMonth();
            if (date.isAfter(upTo)) {
                date = upTo;
            }
            if (entity.booksLockedUntil() != null && !date.isAfter(entity.booksLockedUntil())) {
                date = entity.booksLockedUntil().plusDays(1);
                if (date.isAfter(upTo)) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Books for " + entity.code()
                            + " are locked up to " + entity.booksLockedUntil() + ". Recognise up to a later date");
                }
            }
            Map<Key, BigDecimal> totals = new LinkedHashMap<>();
            BigDecimal net = BigDecimal.ZERO;
            for (Due d : month.getValue()) {
                totals.merge(new Key(d.incomeAccountId(), d.businessLineId()), d.amount(), BigDecimal::add);
                net = net.add(d.amount());
            }
            String memo = "Revenue recognised for " + month.getKey();
            List<LedgerService.DraftLine> lines = new ArrayList<>();
            for (var t : totals.entrySet()) {
                BigDecimal a = t.getValue();
                if (a.signum() > 0) {
                    lines.add(LedgerService.DraftLine.credit(t.getKey().account(), t.getKey().businessLine(), memo, a));
                } else if (a.signum() < 0) {
                    lines.add(LedgerService.DraftLine.debit(t.getKey().account(), t.getKey().businessLine(), memo,
                            a.negate()));
                }
            }
            if (net.signum() > 0) {
                lines.add(LedgerService.DraftLine.debit(deferred, null, memo, net));
            } else if (net.signum() < 0) {
                lines.add(LedgerService.DraftLine.credit(deferred, null, memo, net.negate()));
            }
            LedgerService.PostedEntry entry = null;
            if (lines.size() >= 2) {
                entry = ledger.post(new LedgerService.JournalDraft(entityId, date, memo, "REVENUE_RECOGNITION", null,
                        null, lines));
            }
            // Slices that net to nothing on every account (a credit note against its own invoice)
            // are closed with no journal.
            for (Due d : month.getValue()) {
                jdbc.sql("UPDATE revenue_schedule_lines SET journal_entry_id = :j, posted_on = :d WHERE id = :id")
                        .param("j", entry == null ? null : entry.id())
                        .param("d", date)
                        .param("id", d.id())
                        .update();
            }
            if (entry != null) {
                posted.add(new Posted(entry.number(), date, month.getValue().size(), net));
                recognised = recognised.add(net);
            }
        }
        return new RunResult(posted, Money.of(recognised));
    }
}
