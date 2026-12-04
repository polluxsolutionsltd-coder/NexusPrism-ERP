package ke.nexusprism.erp.consolidation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import ke.nexusprism.erp.accounting.Money;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository.LegalEntity;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Group consolidation: the companies' books added together in the group's currency, with
 * intercompany balances and trading taken out.
 *
 * <p>Each company is translated into the group currency (the tenant's base currency) with the
 * latest rates on or before the report date: assets, liabilities and equity at the closing
 * rate, income and expenses at the average rate. The difference that leaves is the foreign
 * currency translation reserve. Intercompany receivables and payables, and intercompany
 * revenue and expenses, are eliminated; whatever does not cancel out is shown on its own
 * "intercompany difference" line rather than hidden, so the group still balances and the
 * mismatch is visible.
 */
@RestController
@RequestMapping("/api/v1/accounting/consolidation")
public class ConsolidationController {

    private static final BigDecimal ONE = BigDecimal.ONE;

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AuditService audit;

    public ConsolidationController(JdbcClient jdbc, LegalEntityRepository entities, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.audit = audit;
    }

    // ---------------------------------------------------------------- rates

    @GetMapping("/rates")
    @PreAuthorize("hasAuthority('accounting.read')")
    @Transactional(readOnly = true)
    public RateList rates() {
        List<Rate> rates = jdbc.sql("""
                SELECT currency, period_end, closing_rate, average_rate, updated_at
                FROM consolidation_rates ORDER BY period_end DESC, currency
                """)
                .query(Rate.class)
                .list();
        List<String> foreign = entities.findAll().stream().map(LegalEntity::baseCurrency)
                .filter(c -> !c.equals(groupCurrency())).distinct().sorted().toList();
        return new RateList(groupCurrency(), foreign, rates);
    }

    @PutMapping("/rates")
    @PreAuthorize("hasAuthority('accounting.manage')")
    @Transactional
    public Rate saveRate(@Valid @RequestBody RateRequest req) {
        String currency = req.currency().toUpperCase();
        if (currency.equals(groupCurrency())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    currency + " is the group currency and needs no rate");
        }
        Rate saved = jdbc.sql("""
                INSERT INTO consolidation_rates (tenant_id, currency, period_end, closing_rate, average_rate, updated_by)
                VALUES (:tenant, :currency, :periodEnd, :closing, :average, :user)
                ON CONFLICT (tenant_id, currency, period_end) DO UPDATE
                    SET closing_rate = EXCLUDED.closing_rate, average_rate = EXCLUDED.average_rate,
                        updated_by = EXCLUDED.updated_by, updated_at = now()
                RETURNING currency, period_end, closing_rate, average_rate, updated_at
                """)
                .param("tenant", TenantContext.require())
                .param("currency", currency)
                .param("periodEnd", req.periodEnd())
                .param("closing", req.closingRate())
                .param("average", req.averageRate())
                .param("user", AuthenticatedUser.userIdOrNull())
                .query(Rate.class)
                .single();
        audit.record(AuthenticatedUser.userIdOrNull(), "consolidation.rate.saved", "consolidation_rate",
                currency + "@" + req.periodEnd(), Map.of("closingRate", req.closingRate(),
                        "averageRate", req.averageRate()));
        return saved;
    }

    @DeleteMapping("/rates/{currency}/{periodEnd}")
    @PreAuthorize("hasAuthority('accounting.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void deleteRate(@PathVariable String currency, @PathVariable LocalDate periodEnd) {
        int n = jdbc.sql("DELETE FROM consolidation_rates WHERE currency = :c AND period_end = :d")
                .param("c", currency.toUpperCase())
                .param("d", periodEnd)
                .update();
        if (n == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Rate not found");
        }
        audit.record(AuthenticatedUser.userIdOrNull(), "consolidation.rate.deleted", "consolidation_rate",
                currency.toUpperCase() + "@" + periodEnd, Map.of());
    }

    // ---------------------------------------------------------------- report

    @GetMapping
    @PreAuthorize("hasAuthority('accounting.read')")
    @Transactional(readOnly = true)
    public Consolidation consolidate(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        if (to.isBefore(from)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The period ends before it starts");
        }
        String group = groupCurrency();
        // The whole group: intercompany balances are not split by counterparty in the ledger,
        // so they can only be eliminated when every company is in.
        List<LegalEntity> members = entities.findAll().stream()
                .filter(e -> e.isActive() || hasActivity(e.id(), to)).toList();
        if (members.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "There are no companies to consolidate");
        }

        // Rates for every company not keeping its books in the group currency.
        List<EntityColumn> columns = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (LegalEntity e : members) {
            if (e.baseCurrency().equals(group)) {
                columns.add(new EntityColumn(e.id(), e.code(), e.name(), e.baseCurrency(), ONE, ONE, null));
                continue;
            }
            Optional<RateRow> rate = jdbc.sql("""
                    SELECT period_end, closing_rate, average_rate FROM consolidation_rates
                    WHERE currency = :c AND period_end <= :to ORDER BY period_end DESC LIMIT 1
                    """)
                    .param("c", e.baseCurrency())
                    .param("to", to)
                    .query(RateRow.class)
                    .optional();
            if (rate.isEmpty()) {
                if (!missing.contains(e.baseCurrency())) {
                    missing.add(e.baseCurrency());
                }
                continue;
            }
            columns.add(new EntityColumn(e.id(), e.code(), e.name(), e.baseCurrency(), rate.get().closingRate(),
                    rate.get().averageRate(), rate.get().periodEnd()));
        }
        if (!missing.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Add consolidation rates into " + group
                    + " for " + String.join(", ", missing) + " dated on or before " + to);
        }

        int n = columns.size();
        List<String> warnings = new ArrayList<>();
        Map<String, Builder> bs = new TreeMap<>();
        Map<String, Builder> pl = new TreeMap<>();
        BigDecimal[] earningsBefore = zeros(n);
        BigDecimal[] profit = zeros(n);
        BigDecimal[] reserve = zeros(n);
        BigDecimal icRevenue = Money.ZERO;
        BigDecimal icExpense = Money.ZERO;

        for (int i = 0; i < n; i++) {
            EntityColumn col = columns.get(i);
            List<Balance> balances = jdbc.sql("""
                    SELECT a.code, a.name, a.type, a.system_key,
                           coalesce(sum(l.debit - l.credit), 0) AS closing,
                           coalesce(sum(l.debit - l.credit) FILTER (WHERE e.entry_date < :from), 0) AS before,
                           coalesce(sum(l.debit - l.credit) FILTER (WHERE e.entry_date >= :from), 0) AS period
                    FROM journal_lines l
                    JOIN journal_entries e ON e.id = l.entry_id AND e.entry_date <= :to
                    JOIN accounts a ON a.id = l.account_id
                    WHERE l.legal_entity_id = :entity
                    GROUP BY a.code, a.name, a.type, a.system_key
                    ORDER BY a.code
                    """)
                    .param("entity", col.id())
                    .param("from", from)
                    .param("to", to)
                    .query(Balance.class)
                    .list();

            BigDecimal assets = Money.ZERO;
            BigDecimal claims = Money.ZERO; // liabilities and equity
            BigDecimal before = Money.ZERO;
            for (Balance b : balances) {
                switch (b.type()) {
                    case "ASSET" -> {
                        BigDecimal v = translate(b.closing(), col.closingRate());
                        assets = assets.add(v);
                        line(bs, b, n, warnings).add(i, v);
                    }
                    case "LIABILITY", "EQUITY" -> {
                        BigDecimal v = translate(b.closing().negate(), col.closingRate());
                        claims = claims.add(v);
                        line(bs, b, n, warnings).add(i, v);
                    }
                    case "INCOME", "EXPENSE" -> {
                        // Credit-positive profit before the period, at the closing rate.
                        before = before.add(b.before().negate());
                        BigDecimal natural = b.type().equals("INCOME") ? b.period().negate() : b.period();
                        BigDecimal v = translate(natural, col.averageRate());
                        line(pl, b, n, warnings).add(i, v);
                        profit[i] = profit[i].add(b.type().equals("INCOME") ? v : v.negate());
                    }
                    default -> warnings.add("Account " + b.code() + " has an unknown type " + b.type());
                }
            }
            earningsBefore[i] = translate(before, col.closingRate());

            // Trading with other group companies this period, at the same average rate.
            for (Balance b : intercompanyTrading(col.id(), from, to)) {
                Builder target = pl.get(b.code());
                BigDecimal natural = b.type().equals("INCOME") ? b.period().negate() : b.period();
                BigDecimal v = translate(natural, col.averageRate());
                target.elimination = target.elimination.subtract(v);
                if (b.type().equals("INCOME")) {
                    icRevenue = icRevenue.add(v);
                } else {
                    icExpense = icExpense.add(v);
                }
            }
            // Whatever keeps the translated balance sheet balanced is the translation reserve:
            // this period's profit at the closing rate less at the average rate (plus rounding).
            reserve[i] = assets.subtract(claims).subtract(earningsBefore[i]).subtract(profit[i]);
        }

        // Eliminations.
        BigDecimal icReceivable = eliminate(bs, "IC_RECEIVABLE");
        BigDecimal icPayable = eliminate(bs, "IC_PAYABLE");
        BigDecimal balanceDifference = icPayable.subtract(icReceivable);
        BigDecimal tradingDifference = icRevenue.subtract(icExpense);

        List<Line> balanceSheet = new ArrayList<>();
        for (String section : List.of("ASSET", "LIABILITY", "EQUITY")) {
            bs.values().stream().filter(b -> b.type.equals(section)).map(Builder::build).forEach(balanceSheet::add);
        }
        balanceSheet.add(synthetic("EARNINGS_BEFORE", "Earnings before " + from, "EQUITY", earningsBefore, Money.ZERO));
        balanceSheet.add(synthetic("PROFIT", "Profit for the period", "EQUITY", profit, Money.ZERO));
        if (anyNonZero(reserve)) {
            balanceSheet.add(synthetic("TRANSLATION_RESERVE", "Foreign currency translation reserve", "EQUITY",
                    reserve, Money.ZERO));
        }
        if (balanceDifference.signum() != 0) {
            balanceSheet.add(synthetic("IC_DIFFERENCE", "Intercompany difference (unreconciled)", "EQUITY",
                    zeros(n), balanceDifference));
        }

        List<Line> profitAndLoss = new ArrayList<>();
        for (String section : List.of("INCOME", "EXPENSE")) {
            pl.values().stream().filter(b -> b.type.equals(section)).map(Builder::build).forEach(profitAndLoss::add);
        }
        if (tradingDifference.signum() != 0) {
            profitAndLoss.add(synthetic("IC_DIFFERENCE", "Intercompany difference (unreconciled)", "INCOME",
                    zeros(n), tradingDifference));
        }

        BigDecimal assets = total(balanceSheet, "ASSET");
        BigDecimal liabilities = total(balanceSheet, "LIABILITY");
        BigDecimal equity = total(balanceSheet, "EQUITY");
        BigDecimal income = total(profitAndLoss, "INCOME");
        BigDecimal expenses = total(profitAndLoss, "EXPENSE");
        Totals totals = new Totals(assets, liabilities, equity, income, expenses, income.subtract(expenses),
                sum(reserve));
        Intercompany ic = new Intercompany(icReceivable, icPayable, balanceDifference, icRevenue, icExpense,
                tradingDifference);
        if (balanceDifference.signum() != 0 || tradingDifference.signum() != 0) {
            warnings.add("Intercompany balances or trading do not cancel out. Check the intercompany"
                    + " reconciliation for unbilled or unmatched invoices and for rate differences.");
        }
        boolean balanced = assets.compareTo(liabilities.add(equity)) == 0;
        return new Consolidation(group, from, to, columns, balanceSheet, profitAndLoss, ic, totals, balanced,
                warnings);
    }

    // ---------------------------------------------------------------- helpers

    private String groupCurrency() {
        return jdbc.sql("SELECT base_currency FROM tenants WHERE id = :t")
                .param("t", TenantContext.require())
                .query(String.class)
                .single()
                .trim();
    }

    private boolean hasActivity(UUID entityId, LocalDate to) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM journal_entries WHERE legal_entity_id = :e AND entry_date <= :to)")
                .param("e", entityId)
                .param("to", to)
                .query(Boolean.class)
                .single();
    }

    /**
     * Income and expense postings this period that came from trading inside the group: the
     * intercompany revenue and expense accounts, plus any other income or expense account
     * used on an invoice to, or a bill from, a group company.
     */
    private List<Balance> intercompanyTrading(UUID entityId, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                SELECT a.code, a.name, a.type, a.system_key,
                       0 AS closing, 0 AS before, sum(l.debit - l.credit) AS period
                FROM journal_lines l
                JOIN journal_entries e ON e.id = l.entry_id
                JOIN accounts a ON a.id = l.account_id
                WHERE l.legal_entity_id = :entity AND e.entry_date BETWEEN :from AND :to
                  AND a.type IN ('INCOME', 'EXPENSE')
                  AND (a.system_key IN ('IC_REVENUE', 'IC_EXPENSE')
                       OR e.source_type = 'INTERCOMPANY_CREDIT'
                       OR (e.source_type IN ('SALES_INVOICE', 'CREDIT_NOTE') AND EXISTS (
                              SELECT 1 FROM sales_invoices si JOIN customers c ON c.id = si.customer_id
                              WHERE si.id = e.source_id AND c.internal_entity_id IS NOT NULL))
                       OR (e.source_type = 'SUPPLIER_BILL' AND EXISTS (
                              SELECT 1 FROM supplier_bills sb JOIN suppliers s ON s.id = sb.supplier_id
                              WHERE sb.id = e.source_id AND s.internal_entity_id IS NOT NULL)))
                GROUP BY a.code, a.name, a.type, a.system_key
                """)
                .param("entity", entityId)
                .param("from", from)
                .param("to", to)
                .query(Balance.class)
                .list();
    }

    private static BigDecimal translate(BigDecimal amount, BigDecimal rate) {
        return amount.multiply(rate).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal[] zeros(int n) {
        BigDecimal[] a = new BigDecimal[n];
        java.util.Arrays.fill(a, Money.ZERO);
        return a;
    }

    private static boolean anyNonZero(BigDecimal[] values) {
        for (BigDecimal v : values) {
            if (v.signum() != 0) {
                return true;
            }
        }
        return false;
    }

    private static BigDecimal sum(BigDecimal[] values) {
        BigDecimal s = Money.ZERO;
        for (BigDecimal v : values) {
            s = s.add(v);
        }
        return s;
    }

    private static BigDecimal total(List<Line> lines, String section) {
        return lines.stream().filter(l -> l.section().equals(section)).map(Line::consolidated)
                .reduce(Money.ZERO, BigDecimal::add);
    }

    private static Builder line(Map<String, Builder> lines, Balance b, int n, List<String> warnings) {
        Builder existing = lines.get(b.code());
        if (existing == null) {
            Builder created = new Builder(b.code(), b.name(), b.type(), b.systemKey(), n);
            lines.put(b.code(), created);
            return created;
        }
        if (!existing.type.equals(b.type())) {
            warnings.add("Account " + b.code() + " is " + existing.type + " in one company and " + b.type()
                    + " in another; it is shown under " + existing.type + ".");
        }
        if (existing.systemKey == null && b.systemKey() != null) {
            existing.systemKey = b.systemKey();
        }
        return existing;
    }

    /** Takes out every account carrying the key; returns the group-currency total removed. */
    private static BigDecimal eliminate(Map<String, Builder> lines, String systemKey) {
        BigDecimal removed = Money.ZERO;
        for (Builder b : lines.values()) {
            if (systemKey.equals(b.systemKey)) {
                BigDecimal total = sum(b.amounts);
                b.elimination = b.elimination.subtract(total);
                removed = removed.add(total);
            }
        }
        return removed;
    }

    private static Line synthetic(String kind, String name, String section, BigDecimal[] amounts,
            BigDecimal elimination) {
        return new Line(null, name, section, kind, List.of(amounts), elimination, sum(amounts).add(elimination));
    }

    private static final class Builder {
        final String code;
        final String name;
        final String type;
        String systemKey;
        final BigDecimal[] amounts;
        BigDecimal elimination = Money.ZERO;

        Builder(String code, String name, String type, String systemKey, int n) {
            this.code = code;
            this.name = name;
            this.type = type;
            this.systemKey = systemKey;
            this.amounts = zeros(n);
        }

        void add(int i, BigDecimal v) {
            amounts[i] = amounts[i].add(v);
        }

        Line build() {
            return new Line(code, name, type, "ACCOUNT", List.of(amounts), elimination,
                    sum(amounts).add(elimination));
        }
    }

    // ---------------------------------------------------------------- records

    public record RateRequest(
            @NotNull @Pattern(regexp = "^[A-Za-z]{3}$") String currency,
            @NotNull LocalDate periodEnd,
            @NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal closingRate,
            @NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal averageRate) {
    }

    public record Rate(String currency, LocalDate periodEnd, BigDecimal closingRate, BigDecimal averageRate,
            java.time.OffsetDateTime updatedAt) {
    }

    public record RateList(String groupCurrency, List<String> currenciesNeeded, List<Rate> rates) {
    }

    record RateRow(LocalDate periodEnd, BigDecimal closingRate, BigDecimal averageRate) {
    }

    record Balance(String code, String name, String type, String systemKey, BigDecimal closing, BigDecimal before,
            BigDecimal period) {
    }

    public record EntityColumn(UUID id, String code, String name, String currency, BigDecimal closingRate,
            BigDecimal averageRate, LocalDate ratePeriodEnd) {
    }

    /**
     * One row of the report. {@code amounts} lines up with {@code entities}, in the group
     * currency and natural sign (assets and expenses as positive debits; liabilities, equity
     * and income as positive credits).
     */
    public record Line(String code, String name, String section, String kind, List<BigDecimal> amounts,
            BigDecimal elimination, BigDecimal consolidated) {
    }

    public record Intercompany(BigDecimal receivables, BigDecimal payables, BigDecimal balanceDifference,
            BigDecimal revenue, BigDecimal expenses, BigDecimal tradingDifference) {
    }

    public record Totals(BigDecimal assets, BigDecimal liabilities, BigDecimal equity, BigDecimal income,
            BigDecimal expenses, BigDecimal profit, BigDecimal translationReserve) {
    }

    public record Consolidation(String groupCurrency, LocalDate from, LocalDate to, List<EntityColumn> entities,
            List<Line> balanceSheet, List<Line> profitAndLoss, Intercompany intercompany, Totals totals,
            boolean balanced, List<String> warnings) {
    }
}
