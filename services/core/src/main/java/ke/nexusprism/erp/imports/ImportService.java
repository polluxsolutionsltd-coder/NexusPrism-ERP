package ke.nexusprism.erp.imports;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import ke.nexusprism.erp.accounting.AccountRepository;
import ke.nexusprism.erp.accounting.ChartController;
import ke.nexusprism.erp.accounting.LedgerService;
import ke.nexusprism.erp.accounting.Money;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.inventory.MasterDataController;
import ke.nexusprism.erp.inventory.StockDocumentService;
import ke.nexusprism.erp.purchasing.SupplierController;
import ke.nexusprism.erp.sales.CustomerController;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Brings a firm's records in from spreadsheets: customers, suppliers, items, the chart of accounts,
 * opening stock and the opening trial balance.
 *
 * <p>Each row goes through the same checks as a record entered by hand. An import is all or
 * nothing: a check run reports every problem by row and saves nothing; applying saves only when
 * no row has a problem.
 */
@Service
public class ImportService {

    static final int MAX_ROWS = 5000;

    /** What can be imported, the permission each needs, and its columns (* required). */
    public enum Kind {
        CUSTOMERS("sales.manage", false, List.of("code*", "name*", "tax_number", "email", "phone", "address",
                "currency", "payment_terms_days")),
        SUPPLIERS("purchasing.manage", false, List.of("code*", "name*", "tax_number", "email", "phone", "address",
                "currency", "payment_terms_days", "bank_details")),
        ITEMS("inventory.manage", false, List.of("code*", "name*", "description", "kind", "unit", "category",
                "tax_code", "sale_price", "reorder_level")),
        ACCOUNTS("accounting.manage", true, List.of("code*", "name*", "type*", "is_bank")),
        OPENING_STOCK("inventory.adjust", true, List.of("item_code*", "warehouse_code", "quantity*", "unit_cost*")),
        TRIAL_BALANCE("accounting.post", true, List.of("account_code*", "account_name", "debit", "credit"));

        final String permission;
        final boolean perCompany;
        final List<String> columns;

        Kind(String permission, boolean perCompany, List<String> columns) {
            this.permission = permission;
            this.perCompany = perCompany;
            this.columns = columns;
        }

        public static Kind of(String path) {
            try {
                return valueOf(path.toUpperCase(Locale.ROOT).replace('-', '_'));
            } catch (IllegalArgumentException e) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Nothing to import called " + path);
            }
        }
    }

    public record Problem(int row, String message) {
    }

    /**
     * @param created records saved (or that would be saved, on a check run)
     * @param notes   what the import does beyond the rows, e.g. the journal it posts
     */
    public record Result(String kind, int rows, int created, boolean applied, List<Problem> problems, List<String> notes) {
    }

    private final JdbcClient jdbc;
    private final Validator validator;
    private final TransactionTemplate tx;
    private final TransactionTemplate savepoint;
    private final CustomerController customers;
    private final SupplierController suppliers;
    private final MasterDataController items;
    private final ChartController chart;
    private final AccountRepository accounts;
    private final StockDocumentService stockDocuments;
    private final LedgerService ledger;
    private final LegalEntityRepository entities;
    private final AuditService audit;

    public ImportService(JdbcClient jdbc, Validator validator, PlatformTransactionManager transactions,
            CustomerController customers, SupplierController suppliers, MasterDataController items,
            ChartController chart, AccountRepository accounts, StockDocumentService stockDocuments,
            LedgerService ledger, LegalEntityRepository entities, AuditService audit) {
        this.jdbc = jdbc;
        this.validator = validator;
        this.tx = new TransactionTemplate(transactions);
        this.savepoint = new TransactionTemplate(transactions);
        this.savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        this.customers = customers;
        this.suppliers = suppliers;
        this.items = items;
        this.chart = chart;
        this.accounts = accounts;
        this.stockDocuments = stockDocuments;
        this.ledger = ledger;
        this.entities = entities;
        this.audit = audit;
    }

    /** Collects problems and counts while an import runs. */
    private static final class Run {
        final List<Problem> problems = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        int created;

        void problem(int row, String message) {
            problems.add(new Problem(row, message));
        }
    }

    public Result run(Kind kind, String csv, UUID entityId, LocalDate date, boolean apply) {
        boolean allowed = SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals(kind.permission));
        if (!allowed) {
            throw new AccessDeniedException("Needs " + kind.permission);
        }
        if (kind.perCompany && entityId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Choose the company to import into");
        }
        if ((kind == Kind.OPENING_STOCK || kind == Kind.TRIAL_BALANCE) && date == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Choose the opening date");
        }
        List<Csv.Row> rows = Csv.parse(csv == null ? "" : csv);
        Run run = new Run();
        List<String> headers = Csv.headers(csv == null ? "" : csv);
        for (String column : kind.columns) {
            if (column.endsWith("*") && !headers.contains(Csv.key(column.substring(0, column.length() - 1)))) {
                run.problem(1, "The file has no " + column.substring(0, column.length() - 1) + " column");
            }
        }
        if (rows.isEmpty() && run.problems.isEmpty()) {
            run.problem(1, "The file has no rows under the column names");
        }
        if (rows.size() > MAX_ROWS) {
            run.problem(1, "The file has " + rows.size() + " rows; import at most " + MAX_ROWS + " at a time");
        }
        if (!run.problems.isEmpty()) {
            return new Result(kind.name(), rows.size(), 0, false, run.problems, run.notes);
        }
        tx.executeWithoutResult(status -> {
            if (kind.perCompany) {
                entities.require(entityId);
            }
            switch (kind) {
                case CUSTOMERS -> customers(rows, run);
                case SUPPLIERS -> suppliers(rows, run);
                case ITEMS -> items(rows, run);
                case ACCOUNTS -> accounts(rows, run, entityId);
                case OPENING_STOCK -> openingStock(rows, run, entityId, date);
                case TRIAL_BALANCE -> trialBalance(rows, run, entityId, date);
            }
            boolean save = apply && run.problems.isEmpty();
            if (save) {
                audit.record(AuthenticatedUser.userId(), "DATA_IMPORTED", "import", null,
                        Map.of("kind", kind.name(), "rows", rows.size(), "created", run.created));
            } else {
                status.setRollbackOnly();
            }
        });
        run.problems.sort((a, b) -> Integer.compare(a.row(), b.row()));
        return new Result(kind.name(), rows.size(), run.created, apply && run.problems.isEmpty(), run.problems, run.notes);
    }

    // ------------------------------------------------------------------------------------
    // Rows
    // ------------------------------------------------------------------------------------

    /** Checks a request like the API does, then saves it in its own savepoint so one bad row does not spoil the rest. */
    private <T> void save(Run run, int row, T request, Consumer<T> action) {
        if (hasProblem(run, row)) {
            return; // a value on this row could not be read
        }
        Set<ConstraintViolation<T>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            violations.stream()
                    .map(v -> column(v.getPropertyPath().toString()) + " " + v.getMessage())
                    .sorted()
                    .forEach(m -> run.problem(row, m));
            return;
        }
        attempt(run, row, () -> action.accept(request));
        if (!hasProblem(run, row)) {
            run.created++;
        }
    }

    private static boolean hasProblem(Run run, int row) {
        return run.problems.stream().anyMatch(p -> p.row() == row);
    }

    private void attempt(Run run, int row, Runnable action) {
        try {
            savepoint.executeWithoutResult(s -> action.run());
        } catch (ApiException e) {
            run.problem(row, e.getMessage());
        } catch (DuplicateKeyException e) {
            run.problem(row, "Already exists: leave it out of the file, or change its code");
        } catch (DataIntegrityViolationException e) {
            run.problem(row, "A value is not allowed here (" + constraint(e) + ")");
        }
    }

    private static String constraint(DataIntegrityViolationException e) {
        String m = e.getMostSpecificCause().getMessage();
        int i = m == null ? -1 : m.indexOf("constraint \"");
        return i < 0 ? "check the values" : m.substring(i + 12, m.indexOf('"', i + 12));
    }

    /** API field names as the template's column names. */
    private static String column(String field) {
        return switch (field) {
            case "kraPin" -> "tax_number";
            case "paymentTermsDays" -> "payment_terms_days";
            case "isBank" -> "is_bank";
            default -> field.replaceAll("([A-Z])", "_$1").toLowerCase(Locale.ROOT);
        };
    }

    private static boolean firstTime(Set<String> seen, Run run, Csv.Row r, String code, String what) {
        if (code != null && !seen.add(code.toUpperCase(Locale.ROOT))) {
            run.problem(r.number(), what + " " + code + " is in the file twice");
            return false;
        }
        return true;
    }

    private static String taxNumber(Csv.Row r) {
        String v = r.get("tax_number");
        if (v == null) {
            v = r.get("kra_pin");
        }
        if (v == null) {
            v = r.get("tin");
        }
        return v;
    }

    private void customers(List<Csv.Row> rows, Run run) {
        Set<String> seen = new HashSet<>();
        for (Csv.Row r : rows) {
            if (!firstTime(seen, run, r, r.get("code"), "Customer")) {
                continue;
            }
            Integer terms = integer(run, r, "payment_terms_days");
            save(run, r.number(), new CustomerController.CustomerInput(r.get("code"), r.get("name"), taxNumber(r),
                    r.get("email"), r.get("phone"), r.get("address"), r.get("currency"), terms, null, null),
                    customers::create);
        }
    }

    private void suppliers(List<Csv.Row> rows, Run run) {
        Set<String> seen = new HashSet<>();
        for (Csv.Row r : rows) {
            if (!firstTime(seen, run, r, r.get("code"), "Supplier")) {
                continue;
            }
            Integer terms = integer(run, r, "payment_terms_days");
            save(run, r.number(), new SupplierController.SupplierInput(r.get("code"), r.get("name"), taxNumber(r),
                    r.get("email"), r.get("phone"), r.get("address"), r.get("currency"), terms, null, null,
                    r.get("bank_details")), suppliers::create);
        }
    }

    private void items(List<Csv.Row> rows, Run run) {
        Set<String> seen = new HashSet<>();
        for (Csv.Row r : rows) {
            if (!firstTime(seen, run, r, r.get("code"), "Item")) {
                continue;
            }
            BigDecimal price = amount(run, r, "sale_price");
            BigDecimal reorder = amount(run, r, "reorder_level");
            String kind = r.get("kind") == null ? null : r.get("kind").toUpperCase(Locale.ROOT);
            String tax = r.get("tax_code") == null ? null : r.get("tax_code").toUpperCase(Locale.ROOT);
            String code = r.get("code") == null ? null : r.get("code").toUpperCase(Locale.ROOT);
            save(run, r.number(), new MasterDataController.ItemRequest(code, r.get("name"), r.get("description"), kind,
                    null, r.get("unit"), r.get("category"), tax, price, null, reorder, null, null), items::createItem);
        }
    }

    private void accounts(List<Csv.Row> rows, Run run, UUID entityId) {
        Set<String> seen = new HashSet<>();
        for (Csv.Row r : rows) {
            if (!firstTime(seen, run, r, r.get("code"), "Account")) {
                continue;
            }
            String type = r.get("type") == null ? null : r.get("type").toUpperCase(Locale.ROOT);
            String code = r.get("code") == null ? null : r.get("code").toUpperCase(Locale.ROOT);
            save(run, r.number(), new ChartController.NewAccount(entityId, code, r.get("name"), type,
                    yes(r.get("is_bank"))), chart::createAccount);
        }
    }

    // ------------------------------------------------------------------------------------
    // Opening stock: one adjustment per warehouse, against retained earnings
    // ------------------------------------------------------------------------------------

    record StockItem(UUID id, String code, String kind, String tracking) {
    }

    record Warehouse(UUID id, String code) {
    }

    private void openingStock(List<Csv.Row> rows, Run run, UUID entityId, LocalDate date) {
        Map<String, StockItem> itemsByCode = new HashMap<>();
        jdbc.sql("SELECT id, code, kind, tracking FROM items").query(StockItem.class).list()
                .forEach(i -> itemsByCode.put(i.code(), i));
        Map<String, Warehouse> warehouses = new LinkedHashMap<>();
        jdbc.sql("SELECT id, code FROM warehouses WHERE legal_entity_id = :e AND is_active ORDER BY kind <> 'STORE', code")
                .param("e", entityId).query(Warehouse.class).list().forEach(w -> warehouses.put(w.code(), w));
        Map<UUID, List<StockDocumentService.LineInput>> byWarehouse = new LinkedHashMap<>();
        Map<UUID, String> warehouseCodes = new HashMap<>();
        Set<String> seen = new HashSet<>();
        BigDecimal total = Money.ZERO;
        for (Csv.Row r : rows) {
            int n = r.number();
            String code = r.get("item_code") == null ? null : r.get("item_code").toUpperCase(Locale.ROOT);
            StockItem item = code == null ? null : itemsByCode.get(code);
            if (item == null) {
                run.problem(n, code == null ? "item_code is empty" : "No item " + code + ": import the items first");
                continue;
            }
            if (!item.kind().equals("STOCK")) {
                run.problem(n, "Item " + code + " is a service, which is not held in stock");
                continue;
            }
            if (!item.tracking().equals("NONE")) {
                run.problem(n, "Item " + code + " is tracked by " + item.tracking().toLowerCase(Locale.ROOT)
                        + ": add it with a stock adjustment that names each unit");
                continue;
            }
            String whCode = r.get("warehouse_code");
            Warehouse wh = whCode == null ? warehouses.values().stream().findFirst().orElse(null)
                    : warehouses.get(whCode.toUpperCase(Locale.ROOT));
            if (wh == null) {
                run.problem(n, whCode == null ? "This company has no warehouse: add one under Inventory first"
                        : "No warehouse " + whCode + " in this company");
                continue;
            }
            if (!firstTime(seen, run, r, code + " in " + wh.code(), "Item")) {
                continue;
            }
            BigDecimal quantity = amount(run, r, "quantity");
            BigDecimal cost = amount(run, r, "unit_cost");
            if (quantity == null || quantity.signum() <= 0) {
                run.problem(n, "quantity must be more than 0");
                continue;
            }
            if (cost == null || cost.signum() < 0) {
                run.problem(n, "unit_cost must be 0 or more");
                continue;
            }
            byWarehouse.computeIfAbsent(wh.id(), k -> new ArrayList<>())
                    .add(new StockDocumentService.LineInput(item.id(), quantity, cost, null, null, null, null));
            warehouseCodes.put(wh.id(), wh.code());
            total = total.add(quantity.multiply(cost).setScale(2, RoundingMode.HALF_UP));
            run.created++;
        }
        if (!run.problems.isEmpty()) {
            return;
        }
        UUID retained = accounts.requireSystem(entityId, "RETAINED_EARNINGS").id();
        byWarehouse.forEach((warehouseId, lines) -> attempt(run, 0, () -> stockDocuments.post(
                new StockDocumentService.DocumentInput(entityId, "ADJUSTMENT", date, warehouseId, null, null, null,
                        retained, "Opening stock", "Imported opening stock", lines))));
        run.notes.add("Adds stock worth " + Money.ZERO.add(total).toPlainString() + " in " + byWarehouse.size()
                + (byWarehouse.size() == 1 ? " warehouse" : " warehouses") + " ("
                + String.join(", ", warehouseCodes.values()) + "), against retained earnings. Import the trial balance"
                + " afterwards: it sets every account, inventory included, to its opening figure.");
    }

    // ------------------------------------------------------------------------------------
    // Trial balance: posts what each account needs to reach its opening balance
    // ------------------------------------------------------------------------------------

    record Balance(UUID accountId, BigDecimal net) {
    }

    private void trialBalance(List<Csv.Row> rows, Run run, UUID entityId, LocalDate date) {
        Map<String, AccountRepository.Account> byCode = new HashMap<>();
        accounts.findByEntity(entityId).forEach(a -> byCode.put(a.code(), a));
        Map<UUID, BigDecimal> target = new LinkedHashMap<>();
        BigDecimal debits = Money.ZERO;
        BigDecimal credits = Money.ZERO;
        Set<String> seen = new HashSet<>();
        for (Csv.Row r : rows) {
            int n = r.number();
            String code = r.get("account_code") == null ? null : r.get("account_code").toUpperCase(Locale.ROOT);
            AccountRepository.Account account = code == null ? null : byCode.get(code);
            if (account == null) {
                run.problem(n, code == null ? "account_code is empty" : "No account " + code + " in this company's chart");
                continue;
            }
            if (!firstTime(seen, run, r, code, "Account")) {
                continue;
            }
            BigDecimal debit = amount(run, r, "debit");
            BigDecimal credit = amount(run, r, "credit");
            debit = debit == null ? Money.ZERO : debit;
            credit = credit == null ? Money.ZERO : credit;
            if (debit.signum() < 0 || credit.signum() < 0) {
                run.problem(n, "Enter a debit or a credit, not a negative amount");
                continue;
            }
            debits = debits.add(debit);
            credits = credits.add(credit);
            target.put(account.id(), debit.subtract(credit));
            run.created++;
        }
        if (debits.compareTo(credits) != 0) {
            run.problem(0, "Debits (" + debits.toPlainString() + ") and credits (" + credits.toPlainString()
                    + ") must be equal; the difference is " + debits.subtract(credits).abs().toPlainString());
        }
        if (!run.problems.isEmpty()) {
            return;
        }
        // What the books already say at the opening date, e.g. from opening stock.
        Map<UUID, BigDecimal> current = new HashMap<>();
        jdbc.sql("""
                SELECT l.account_id, sum(l.debit - l.credit) AS net
                FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
                WHERE e.legal_entity_id = :entity AND e.entry_date <= :date
                GROUP BY l.account_id
                """).param("entity", entityId).param("date", date).query(Balance.class).list()
                .forEach(b -> current.put(b.accountId(), b.net()));
        Set<UUID> all = new HashSet<>(target.keySet());
        all.addAll(current.keySet());
        String memo = "Opening balances at " + date;
        List<LedgerService.DraftLine> lines = new ArrayList<>();
        for (UUID account : all) {
            BigDecimal diff = target.getOrDefault(account, Money.ZERO).subtract(current.getOrDefault(account, Money.ZERO));
            if (diff.signum() > 0) {
                lines.add(LedgerService.DraftLine.debit(account, null, memo, diff));
            } else if (diff.signum() < 0) {
                lines.add(LedgerService.DraftLine.credit(account, null, memo, diff.negate()));
            }
        }
        if (lines.isEmpty()) {
            run.notes.add("The books already show these balances at " + date + ". Nothing to post.");
            return;
        }
        attempt(run, 0, () -> ledger.post(new LedgerService.JournalDraft(entityId, date, memo, "OPENING_BALANCE",
                null, null, lines)));
        run.notes.add("Posts one journal dated " + date + " with " + lines.size() + " lines, totalling "
                + debits.toPlainString() + ". Accounts not in the file are set to zero at that date.");
    }

    // ------------------------------------------------------------------------------------
    // Values
    // ------------------------------------------------------------------------------------

    /** A number as people type it in a spreadsheet: 1,250,000.00, KES 1 250, (300) for minus 300. */
    private static BigDecimal amount(Run run, Csv.Row r, String column) {
        String v = r.get(column);
        if (v == null) {
            return null;
        }
        boolean negative = v.startsWith("(") && v.endsWith(")") || v.startsWith("-");
        String digits = v.replaceAll("[^0-9.]", "");
        try {
            BigDecimal n = new BigDecimal(digits);
            return negative ? n.negate() : n;
        } catch (NumberFormatException e) {
            run.problem(r.number(), column + " \"" + v + "\" is not a number");
            return null;
        }
    }

    private static Integer integer(Run run, Csv.Row r, String column) {
        BigDecimal n = amount(run, r, column);
        if (n == null) {
            return null;
        }
        try {
            return n.intValueExact();
        } catch (ArithmeticException e) {
            run.problem(r.number(), column + " must be a whole number");
            return null;
        }
    }

    private static Boolean yes(String v) {
        return v != null && List.of("yes", "y", "true", "1", "x").contains(v.toLowerCase(Locale.ROOT));
    }
}
