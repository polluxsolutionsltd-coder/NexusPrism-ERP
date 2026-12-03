package ke.nexusprism.erp.accounting;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounting/reports")
public class ReportController {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AccountRepository accounts;

    public ReportController(JdbcClient jdbc, LegalEntityRepository entities, AccountRepository accounts) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.accounts = accounts;
    }

    /** Balances of every account with activity up to and including {@code asOf}. */
    @GetMapping("/trial-balance")
    @PreAuthorize("hasAuthority('accounting.read')")
    @Transactional(readOnly = true)
    public TrialBalance trialBalance(@RequestParam UUID entityId, @RequestParam(required = false) LocalDate asOf) {
        entities.require(entityId);
        LocalDate date = asOf != null ? asOf : LocalDate.now();
        List<TrialBalanceRow> rows = jdbc.sql("""
                SELECT a.id AS account_id, a.code, a.name, a.type,
                       coalesce(sum(l.debit), 0) AS debit, coalesce(sum(l.credit), 0) AS credit
                FROM accounts a
                JOIN journal_lines l ON l.account_id = a.id
                JOIN journal_entries e ON e.id = l.entry_id AND e.entry_date <= :asOf
                WHERE a.legal_entity_id = :entity
                GROUP BY a.id, a.code, a.name, a.type
                ORDER BY a.code
                """)
                .param("entity", entityId)
                .param("asOf", date)
                .query((rs, n) -> {
                    BigDecimal net = rs.getBigDecimal("debit").subtract(rs.getBigDecimal("credit"));
                    return new TrialBalanceRow(rs.getObject("account_id", UUID.class), rs.getString("code"),
                            rs.getString("name"), rs.getString("type"),
                            net.signum() > 0 ? net : Money.ZERO, net.signum() < 0 ? net.negate() : Money.ZERO);
                })
                .list();
        BigDecimal debit = rows.stream().map(TrialBalanceRow::debit).reduce(Money.ZERO, BigDecimal::add);
        BigDecimal credit = rows.stream().map(TrialBalanceRow::credit).reduce(Money.ZERO, BigDecimal::add);
        return new TrialBalance(entityId, date, rows, debit, credit);
    }

    /**
     * Income and expenses between two dates, split by business line. Amounts are positive
     * for income earned and costs incurred. With {@code businessLineId}, only that line's.
     */
    @GetMapping("/profit-and-loss")
    @PreAuthorize("hasAuthority('accounting.read')")
    @Transactional(readOnly = true)
    public ProfitAndLoss profitAndLoss(@RequestParam UUID entityId, @RequestParam LocalDate from,
            @RequestParam LocalDate to, @RequestParam(required = false) UUID businessLineId) {
        entities.require(entityId);
        List<ProfitAndLossRow> rows = jdbc.sql("""
                SELECT a.code AS account_code, a.name AS account_name, a.type,
                       coalesce(b.code, 'UNASSIGNED') AS business_line,
                       CASE WHEN a.type = 'INCOME' THEN sum(l.credit - l.debit) ELSE sum(l.debit - l.credit) END AS amount
                FROM journal_lines l
                JOIN journal_entries e ON e.id = l.entry_id
                JOIN accounts a ON a.id = l.account_id
                LEFT JOIN business_lines b ON b.id = l.business_line_id
                WHERE l.legal_entity_id = :entity AND a.type IN ('INCOME', 'EXPENSE')
                  AND e.entry_date BETWEEN :from AND :to
                  AND (CAST(:businessLine AS uuid) IS NULL OR l.business_line_id = :businessLine)
                GROUP BY a.code, a.name, a.type, b.code
                ORDER BY a.code, business_line
                """)
                .param("entity", entityId)
                .param("from", from)
                .param("to", to)
                .param("businessLine", businessLineId)
                .query(ProfitAndLossRow.class)
                .list();
        BigDecimal income = sum(rows, "INCOME");
        BigDecimal expenses = sum(rows, "EXPENSE");
        return new ProfitAndLoss(entityId, from, to, rows, income, expenses, income.subtract(expenses));
    }

    /** Every posting to one account between two dates, with the opening and running balance. */
    @GetMapping("/account-ledger")
    @PreAuthorize("hasAuthority('accounting.read')")
    @Transactional(readOnly = true)
    public AccountLedger accountLedger(@RequestParam UUID accountId, @RequestParam LocalDate from,
            @RequestParam LocalDate to) {
        var account = accounts.findById(accountId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Account not found"));
        BigDecimal opening = jdbc.sql("""
                SELECT coalesce(sum(l.debit - l.credit), 0) FROM journal_lines l
                JOIN journal_entries e ON e.id = l.entry_id
                WHERE l.account_id = :account AND e.entry_date < :from
                """)
                .param("account", accountId)
                .param("from", from)
                .query(BigDecimal.class)
                .single();
        List<LedgerRow> rows = new ArrayList<>();
        BigDecimal[] running = {Money.of(opening)};
        jdbc.sql("""
                SELECT e.id AS entry_id, e.number, e.entry_date, e.memo, e.source_type, l.description, l.debit, l.credit
                FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
                WHERE l.account_id = :account AND e.entry_date BETWEEN :from AND :to
                ORDER BY e.entry_date, e.number, l.line_no
                """)
                .param("account", accountId)
                .param("from", from)
                .param("to", to)
                .query(rs -> {
                    running[0] = running[0].add(rs.getBigDecimal("debit")).subtract(rs.getBigDecimal("credit"));
                    rows.add(new LedgerRow(rs.getObject("entry_id", UUID.class), rs.getString("number"),
                            rs.getObject("entry_date", LocalDate.class), rs.getString("memo"),
                            rs.getString("source_type"), rs.getString("description"), rs.getBigDecimal("debit"),
                            rs.getBigDecimal("credit"), running[0]));
                });
        return new AccountLedger(account, from, to, Money.of(opening), rows, running[0]);
    }

    private static BigDecimal sum(List<ProfitAndLossRow> rows, String type) {
        return rows.stream().filter(r -> r.type().equals(type)).map(ProfitAndLossRow::amount)
                .reduce(Money.ZERO, BigDecimal::add);
    }

    public record TrialBalanceRow(UUID accountId, String code, String name, String type, BigDecimal debit,
            BigDecimal credit) {
    }

    public record TrialBalance(UUID entityId, LocalDate asOf, List<TrialBalanceRow> rows, BigDecimal totalDebit,
            BigDecimal totalCredit) {
    }

    public record ProfitAndLossRow(String accountCode, String accountName, String type, String businessLine,
            BigDecimal amount) {
    }

    public record ProfitAndLoss(UUID entityId, LocalDate from, LocalDate to, List<ProfitAndLossRow> rows,
            BigDecimal totalIncome, BigDecimal totalExpenses, BigDecimal netProfit) {
    }

    /** Balances are debit-positive: a credit balance is negative. */
    public record LedgerRow(UUID entryId, String number, LocalDate entryDate, String memo, String sourceType,
            String description, BigDecimal debit, BigDecimal credit, BigDecimal balance) {
    }

    public record AccountLedger(AccountRepository.Account account, LocalDate from, LocalDate to,
            BigDecimal openingBalance, List<LedgerRow> rows, BigDecimal closingBalance) {
    }
}
