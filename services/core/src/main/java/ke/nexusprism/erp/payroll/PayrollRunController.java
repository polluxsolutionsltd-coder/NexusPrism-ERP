package ke.nexusprism.erp.payroll;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.accounting.AccountRepository;
import ke.nexusprism.erp.accounting.LedgerService;
import ke.nexusprism.erp.accounting.LedgerService.DraftLine;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Monthly payroll runs. A run is prepared as a draft from everyone's pay terms, approved
 * timesheet hours and unpaid leave; one-off lines can be added; approving it posts it to the
 * ledger and locks it; recording the payment clears net salaries payable against the bank.
 */
@RestController
@RequestMapping("/api/v1/payroll")
public class PayrollRunController {

    private final JdbcClient jdbc;
    private final PayController pay;
    private final LedgerService ledger;
    private final AccountRepository accounts;
    private final LegalEntityRepository entities;
    private final AuditService audit;
    private final CountryPayrollRatesController countryRates;
    private final tools.jackson.databind.ObjectMapper json;

    public PayrollRunController(JdbcClient jdbc, PayController pay, LedgerService ledger, AccountRepository accounts,
            LegalEntityRepository entities, AuditService audit, CountryPayrollRatesController countryRates,
            tools.jackson.databind.ObjectMapper json) {
        this.countryRates = countryRates;
        this.json = json;
        this.jdbc = jdbc;
        this.pay = pay;
        this.ledger = ledger;
        this.accounts = accounts;
        this.entities = entities;
        this.audit = audit;
    }

    private static ApiException unprocessable(String m) {
        return PayController.unprocessable(m);
    }

    private static boolean has(String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> permission.equals(a.getAuthority()));
    }

    // -----------------------------------------------------------------------------
    // Reading
    // -----------------------------------------------------------------------------

    public record Run(UUID id, UUID legalEntityId, String number, LocalDate period, LocalDate payDate, String status,
            String notes, UUID journalEntryId, String journalNumber, UUID paymentEntryId, String paymentNumber,
            LocalDate paidOn, String createdByName, String approvedByName, OffsetDateTime approvedAt, int people,
            BigDecimal grossPay, BigDecimal paye, BigDecimal nssf, BigDecimal shif, BigDecimal housingLevy,
            BigDecimal otherDeductions, BigDecimal netPay, BigDecimal employerNssf, BigDecimal employerHousing,
            BigDecimal nita, BigDecimal statutoryEmployee, BigDecimal statutoryEmployer) {
    }

    private static final String RUN_SQL = """
            SELECT r.id, r.legal_entity_id, r.number, r.period, r.pay_date, r.status, r.notes, r.journal_entry_id,
                   je.number AS journal_number, r.payment_entry_id, pe.number AS payment_number, r.paid_on,
                   cu.full_name AS created_by_name, au.full_name AS approved_by_name, r.approved_at,
                   count(p.id) AS people, coalesce(sum(p.gross_pay), 0) AS gross_pay, coalesce(sum(p.paye), 0) AS paye,
                   coalesce(sum(p.nssf_tier1 + p.nssf_tier2), 0) AS nssf, coalesce(sum(p.shif), 0) AS shif,
                   coalesce(sum(p.housing_levy), 0) AS housing_levy,
                   coalesce(sum(p.other_deductions), 0) AS other_deductions, coalesce(sum(p.net_pay), 0) AS net_pay,
                   coalesce(sum(p.employer_nssf), 0) AS employer_nssf,
                   coalesce(sum(p.employer_housing), 0) AS employer_housing, coalesce(sum(p.nita), 0) AS nita,
                   coalesce(sum(p.statutory_employee), 0) AS statutory_employee,
                   coalesce(sum(p.statutory_employer), 0) AS statutory_employer
            FROM payroll_runs r
            LEFT JOIN payslips p ON p.run_id = r.id
            LEFT JOIN journal_entries je ON je.id = r.journal_entry_id
            LEFT JOIN journal_entries pe ON pe.id = r.payment_entry_id
            LEFT JOIN users cu ON cu.id = r.created_by
            LEFT JOIN users au ON au.id = r.approved_by
            """;
    private static final String RUN_GROUP = " GROUP BY r.id, je.number, pe.number, cu.full_name, au.full_name";

    public record Slip(UUID id, UUID runId, UUID staffId, String staffCode, String staffName, String department,
            String kraPin, String nssfNumber, String shifNumber, String nationalId, String jobTitle, String payBasis,
            BigDecimal hours, BigDecimal unpaidDays, BigDecimal grossPay, BigDecimal taxableGross, BigDecimal nssfTier1,
            BigDecimal nssfTier2, BigDecimal shif, BigDecimal housingLevy, BigDecimal taxablePay, BigDecimal taxCharged,
            BigDecimal personalRelief, BigDecimal paye, BigDecimal otherDeductions, BigDecimal netPay,
            BigDecimal employerNssf, BigDecimal employerHousing, BigDecimal nita, String paymentMethod, String payTo,
            String countryCode, @com.fasterxml.jackson.annotation.JsonRawValue String statutory,
            BigDecimal statutoryEmployee, BigDecimal statutoryEmployer) {
    }

    private static final String SLIP_SQL = """
            SELECT p.id, p.run_id, p.staff_id, s.code AS staff_code, s.name AS staff_name, s.department, s.kra_pin,
                   s.nssf_number, s.shif_number, s.national_id, s.job_title, p.pay_basis, p.hours, p.unpaid_days,
                   p.gross_pay, p.taxable_gross, p.nssf_tier1, p.nssf_tier2, p.shif, p.housing_levy, p.taxable_pay,
                   p.tax_charged, p.personal_relief, p.paye, p.other_deductions, p.net_pay, p.employer_nssf,
                   p.employer_housing, p.nita, p.payment_method, p.pay_to, p.country_code, p.statutory::text AS statutory,
                   p.statutory_employee, p.statutory_employer
            FROM payslips p JOIN staff s ON s.id = p.staff_id
            """;

    public record SlipLine(long id, String kind, String name, BigDecimal amount, boolean taxable, String source) {
    }

    public record Warning(UUID staffId, String staffName, String message) {
    }

    public record RunDetail(Run run, List<Slip> payslips, List<Warning> warnings) {
    }

    public record SlipDetail(Run run, Slip payslip, List<SlipLine> lines) {
    }

    @GetMapping("/runs")
    @PreAuthorize("hasAuthority('payroll.read')")
    @Transactional(readOnly = true)
    public List<Run> list(@RequestParam UUID entityId) {
        return jdbc.sql(RUN_SQL + " WHERE r.legal_entity_id = :entity" + RUN_GROUP + " ORDER BY r.period DESC")
                .param("entity", entityId)
                .query(Run.class)
                .list();
    }

    Run run(UUID id) {
        return jdbc.sql(RUN_SQL + " WHERE r.id = :id" + RUN_GROUP)
                .param("id", id)
                .query(Run.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Payroll run not found"));
    }

    @GetMapping("/runs/{id}")
    @PreAuthorize("hasAuthority('payroll.read')")
    @Transactional(readOnly = true)
    public RunDetail get(@PathVariable UUID id) {
        Run r = run(id);
        List<Slip> slips = slips(id);
        List<Warning> warnings = new ArrayList<>();
        for (Slip s : slips) {
            if (s.netPay().signum() < 0) {
                warnings.add(new Warning(s.staffId(), s.staffName(), "Deductions are more than pay; net pay is negative"));
            } else if (s.netPay().compareTo(s.grossPay().divide(BigDecimal.valueOf(3), 2, RoundingMode.HALF_UP)) < 0) {
                // Employment Act s.19(3): deductions may not leave less than a third of pay.
                warnings.add(new Warning(s.staffId(), s.staffName(), "Net pay is under a third of gross pay"));
            }
            if (s.kraPin() == null) {
                warnings.add(new Warning(s.staffId(), s.staffName(), "No KRA PIN on the employee record"));
            }
        }
        if (r.status().equals("DRAFT")) {
            LocalDate start = r.period();
            LocalDate end = start.plusMonths(1).minusDays(1);
            jdbc.sql("""
                    SELECT s.id, s.name FROM staff s LEFT JOIN staff_pay p ON p.staff_id = s.id
                    WHERE s.legal_entity_id = :entity AND s.employment_type <> 'CONSULTANT' AND p.staff_id IS NULL
                      AND (s.hire_date IS NULL OR s.hire_date <= :end) AND (s.end_date IS NULL OR s.end_date >= :start)
                      AND s.is_active
                    ORDER BY s.name
                    """)
                    .param("entity", r.legalEntityId())
                    .param("start", start)
                    .param("end", end)
                    .query((rs, n) -> new Warning(rs.getObject("id", UUID.class), rs.getString("name"),
                            "No pay terms set, so not on this run"))
                    .list()
                    .forEach(warnings::add);
        }
        return new RunDetail(r, slips, warnings);
    }

    List<Slip> slips(UUID runId) {
        return jdbc.sql(SLIP_SQL + " WHERE p.run_id = :run ORDER BY s.name").param("run", runId).query(Slip.class).list();
    }

    public Slip slip(UUID id) {
        return jdbc.sql(SLIP_SQL + " WHERE p.id = :id").param("id", id).query(Slip.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Payslip not found"));
    }

    List<SlipLine> lines(UUID slipId) {
        return jdbc.sql("""
                SELECT id, kind, name, amount, taxable, source FROM payslip_lines WHERE payslip_id = :slip
                ORDER BY kind DESC, CASE source WHEN 'BASIC' THEN 0 WHEN 'HOURS' THEN 1 WHEN 'RECURRING' THEN 2 ELSE 3 END, id
                """)
                .param("slip", slipId)
                .query(SlipLine.class)
                .list();
    }

    /**
     * A payslip with its run and lines. Payroll staff see any; an employee sees their own once
     * the run is approved.
     */
    @GetMapping("/payslips/{id}")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public SlipDetail payslip(@PathVariable UUID id) {
        Slip s = slip(id);
        Run r = run(s.runId());
        requireCanSee(s, r);
        return new SlipDetail(r, s, lines(id));
    }

    public void requireCanSee(Slip s, Run r) {
        if (has("payroll.read")) {
            return;
        }
        UUID owner = jdbc.sql("SELECT user_id FROM staff WHERE id = :id").param("id", s.staffId())
                .query(UUID.class).optional().orElse(null);
        if (owner == null || !owner.equals(AuthenticatedUser.userId()) || r.status().equals("DRAFT")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only see your own payslips");
        }
    }

    public record MySlip(UUID id, String runNumber, LocalDate period, LocalDate payDate, BigDecimal grossPay,
            BigDecimal netPay) {
    }

    /** The signed-in user's payslips from approved runs. */
    @GetMapping("/me/payslips")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public List<MySlip> mine(@RequestParam UUID entityId) {
        return jdbc.sql("""
                SELECT p.id, r.number AS run_number, r.period, r.pay_date, p.gross_pay, p.net_pay
                FROM payslips p JOIN payroll_runs r ON r.id = p.run_id JOIN staff s ON s.id = p.staff_id
                WHERE r.legal_entity_id = :entity AND s.user_id = :user AND r.status <> 'DRAFT'
                ORDER BY r.period DESC
                """)
                .param("entity", entityId)
                .param("user", AuthenticatedUser.userId())
                .query(MySlip.class)
                .list();
    }

    // -----------------------------------------------------------------------------
    // Preparing
    // -----------------------------------------------------------------------------

    public record RunRequest(@NotNull UUID entityId, @NotNull LocalDate period, @NotNull LocalDate payDate,
            String notes) {
    }

    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    public RunDetail create(@Valid @RequestBody RunRequest r) {
        var entity = entities.require(r.entityId());
        var pack = ke.nexusprism.erp.countries.CountryPacks.of(entity.countryCode());
        if (!pack.payroll()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Payroll for companies in " + pack.name()
                    + " is not available yet");
        }
        LocalDate period = r.period().withDayOfMonth(1);
        if (r.payDate().isBefore(period)) {
            throw unprocessable("The pay date is before the month being paid");
        }
        UUID id = UUID.randomUUID();
        String number = "PAY-" + period.format(DateTimeFormatter.ofPattern("yyyy-MM"));
        try {
            jdbc.sql("""
                    INSERT INTO payroll_runs (id, tenant_id, legal_entity_id, number, period, pay_date, notes, created_by)
                    VALUES (:id, :tenant, :entity, :number, :period, :payDate, :notes, :user)
                    """)
                    .param("id", id)
                    .param("tenant", TenantContext.require())
                    .param("entity", r.entityId())
                    .param("number", number)
                    .param("period", period)
                    .param("payDate", r.payDate())
                    .param("notes", PayController.blankToNull(r.notes()))
                    .param("user", AuthenticatedUser.userId())
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "There is already a payroll run for "
                    + period.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.UK)));
        }
        build(id, r.entityId(), period);
        return get(id);
    }

    /** Works the draft out again from current pay terms, hours and leave, keeping one-off lines. */
    @PostMapping("/runs/{id}/recalculate")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    public RunDetail recalculate(@PathVariable UUID id) {
        Run r = draft(id);
        build(id, r.legalEntityId(), r.period());
        return get(id);
    }

    @DeleteMapping("/runs/{id}")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    public void delete(@PathVariable UUID id) {
        draft(id);
        jdbc.sql("DELETE FROM payroll_runs WHERE id = :id").param("id", id).update();
    }

    private Run draft(UUID id) {
        Run r = run(id);
        if (!r.status().equals("DRAFT")) {
            throw unprocessable("Payroll run " + r.number() + " is " + r.status().toLowerCase() + " and cannot be changed");
        }
        return r;
    }

    private record Payee(UUID staffId, String name, LocalDate hireDate, LocalDate endDate, String payBasis,
            BigDecimal basicSalary, BigDecimal hourlyRate, String paymentMethod, String bankName, String bankBranch,
            String bankAccount, String mpesaPhone) {
    }

    private record OneOff(UUID staffId, String kind, String name, BigDecimal amount, boolean taxable) {
    }

    private void build(UUID runId, UUID entityId, LocalDate period) {
        LocalDate end = period.plusMonths(1).minusDays(1);
        String country = entities.require(entityId).countryCode();
        boolean kenya = country.equals("KE");
        PayCalculator.Rates rates = kenya ? pay.ratesOn(end).toRates() : null;
        GeneralPayCalculator.Rates general = kenya ? null : countryRates.ratesOn(country, end).toRates();
        List<OneOff> keep = jdbc.sql("""
                SELECT p.staff_id, l.kind, l.name, l.amount, l.taxable FROM payslip_lines l
                JOIN payslips p ON p.id = l.payslip_id WHERE p.run_id = :run AND l.source = 'ONE_OFF' ORDER BY l.id
                """)
                .param("run", runId)
                .query(OneOff.class)
                .list();
        // Each person keeps the same payslip when the run is worked out again.
        Map<UUID, UUID> existing = new java.util.HashMap<>();
        jdbc.sql("SELECT staff_id, id FROM payslips WHERE run_id = :run").param("run", runId)
                .query((rs, n) -> existing.put(rs.getObject("staff_id", UUID.class), rs.getObject("id", UUID.class)))
                .list();
        jdbc.sql("DELETE FROM payslips WHERE run_id = :run").param("run", runId).update();

        Set<LocalDate> holidays = new HashSet<>(jdbc.sql(
                "SELECT holiday_date FROM public_holidays WHERE holiday_date BETWEEN :start AND :end")
                .param("start", period).param("end", end).query(LocalDate.class).list());
        int monthDays = workingDays(period, end, holidays);

        List<Payee> payees = jdbc.sql("""
                SELECT s.id AS staff_id, s.name, s.hire_date, s.end_date, p.pay_basis, p.basic_salary, p.hourly_rate,
                       p.payment_method, p.bank_name, p.bank_branch, p.bank_account, p.mpesa_phone
                FROM staff s JOIN staff_pay p ON p.staff_id = s.id
                WHERE s.legal_entity_id = :entity AND p.on_payroll AND s.employment_type <> 'CONSULTANT'
                  AND (s.hire_date IS NULL OR s.hire_date <= :end) AND (s.end_date IS NULL OR s.end_date >= :start)
                ORDER BY s.name
                """)
                .param("entity", entityId)
                .param("start", period)
                .param("end", end)
                .query(Payee.class)
                .list();

        for (Payee p : payees) {
            List<PayCalculator.Line> calc = new ArrayList<>();
            List<Object[]> rows = new ArrayList<>();
            BigDecimal hours = null;
            BigDecimal unpaid = BigDecimal.ZERO;
            LocalDate from = p.hireDate() != null && p.hireDate().isAfter(period) ? p.hireDate() : period;
            LocalDate to = p.endDate() != null && p.endDate().isBefore(end) ? p.endDate() : end;
            if (p.payBasis().equals("MONTHLY")) {
                int employed = workingDays(from, to, holidays);
                unpaid = unpaidLeaveDays(p.staffId(), from, to, holidays);
                BigDecimal paidDays = BigDecimal.valueOf(employed).subtract(unpaid).max(BigDecimal.ZERO);
                BigDecimal basic;
                String label = "Basic salary";
                if (paidDays.compareTo(BigDecimal.valueOf(monthDays)) >= 0 || monthDays == 0) {
                    basic = p.basicSalary();
                } else {
                    basic = p.basicSalary().multiply(paidDays).divide(BigDecimal.valueOf(monthDays), 2, RoundingMode.HALF_UP);
                    label = "Basic salary (" + paidDays.stripTrailingZeros().toPlainString() + " of " + monthDays
                            + " working days)";
                }
                if (basic.signum() > 0) {
                    rows.add(new Object[] {"EARNING", label, basic, true, "BASIC"});
                }
            } else {
                hours = jdbc.sql("""
                        SELECT coalesce(sum(hours), 0) FROM timesheet_entries
                        WHERE staff_id = :staff AND status = 'APPROVED' AND work_date BETWEEN :start AND :end
                        """)
                        .param("staff", p.staffId())
                        .param("start", from)
                        .param("end", to)
                        .query(BigDecimal.class)
                        .single();
                BigDecimal amount = PayCalculator.money(hours.multiply(p.hourlyRate()));
                if (amount.signum() > 0) {
                    rows.add(new Object[] {"EARNING", "Hours worked (" + hours.stripTrailingZeros().toPlainString()
                            + " h at " + p.hourlyRate().stripTrailingZeros().toPlainString() + ")", amount, true, "HOURS"});
                }
            }
            jdbc.sql("""
                    SELECT kind, name, amount, taxable FROM staff_pay_items
                    WHERE staff_id = :staff AND from_month <= :period AND (to_month IS NULL OR to_month >= :period)
                    ORDER BY kind DESC, name
                    """)
                    .param("staff", p.staffId())
                    .param("period", period)
                    .query((rs, n) -> new Object[] {rs.getString("kind"), rs.getString("name"),
                            rs.getBigDecimal("amount"), rs.getBoolean("taxable"), "RECURRING"})
                    .list()
                    .forEach(rows::add);
            for (OneOff o : keep) {
                if (o.staffId().equals(p.staffId())) {
                    rows.add(new Object[] {o.kind(), o.name(), o.amount(), o.taxable(), "ONE_OFF"});
                }
            }
            if (rows.isEmpty()) {
                // Hourly staff with no approved hours and nothing else to pay are left off.
                continue;
            }
            UUID slipId = existing.getOrDefault(p.staffId(), UUID.randomUUID());
            String payTo = switch (p.paymentMethod()) {
                case "BANK" -> p.bankName() + (p.bankBranch() != null ? " " + p.bankBranch() : "") + " · " + p.bankAccount();
                case "MPESA" -> "M-PESA " + p.mpesaPhone();
                default -> "Cash";
            };
            jdbc.sql("""
                    INSERT INTO payslips (id, tenant_id, run_id, staff_id, pay_basis, hours, unpaid_days, payment_method,
                        pay_to, country_code)
                    VALUES (:id, :tenant, :run, :staff, :basis, :hours, :unpaid, :method, :payTo, :country)
                    """)
                    .param("country", country)
                    .param("id", slipId)
                    .param("tenant", TenantContext.require())
                    .param("run", runId)
                    .param("staff", p.staffId())
                    .param("basis", p.payBasis())
                    .param("hours", hours)
                    .param("unpaid", unpaid)
                    .param("method", p.paymentMethod())
                    .param("payTo", payTo)
                    .update();
            for (Object[] row : rows) {
                jdbc.sql("""
                        INSERT INTO payslip_lines (tenant_id, payslip_id, kind, name, amount, taxable, source)
                        VALUES (:tenant, :slip, :kind, :name, :amount, :taxable, :source)
                        """)
                        .param("tenant", TenantContext.require())
                        .param("slip", slipId)
                        .param("kind", row[0])
                        .param("name", row[1])
                        .param("amount", row[2])
                        .param("taxable", row[3])
                        .param("source", row[4])
                        .update();
                calc.add(new PayCalculator.Line((String) row[0], (BigDecimal) row[2], (Boolean) row[3]));
            }
            if (kenya) {
                store(slipId, PayCalculator.compute(calc, rates));
            } else {
                store(slipId, GeneralPayCalculator.compute(calc, general, payees.size()));
            }
        }
    }

    /** Saves a payslip worked out by the general engine (countries other than Kenya). */
    private void store(UUID slipId, GeneralPayCalculator.Result c) {
        jdbc.sql("""
                UPDATE payslips SET gross_pay = :gross, taxable_gross = :taxableGross, nssf_tier1 = 0, nssf_tier2 = 0,
                       shif = 0, housing_levy = 0, taxable_pay = :taxablePay, tax_charged = :tax,
                       personal_relief = :relief, paye = :paye, other_deductions = :other, net_pay = :net,
                       employer_nssf = 0, employer_housing = 0, nita = 0, statutory = CAST(:statutory AS jsonb),
                       statutory_employee = :ee, statutory_employer = :er
                WHERE id = :id
                """)
                .param("id", slipId)
                .param("gross", c.grossPay())
                .param("taxableGross", c.taxableGross())
                .param("taxablePay", c.taxablePay())
                .param("tax", c.taxCharged())
                .param("relief", c.personalRelief())
                .param("paye", c.paye())
                .param("other", c.otherDeductions())
                .param("net", c.netPay())
                .param("statutory", json.writeValueAsString(c.contributions()))
                .param("ee", c.statutoryEmployee())
                .param("er", c.statutoryEmployer())
                .update();
    }

    private void store(UUID slipId, PayCalculator.Result c) {
        jdbc.sql("""
                UPDATE payslips SET gross_pay = :gross, taxable_gross = :taxableGross, nssf_tier1 = :t1,
                       nssf_tier2 = :t2, shif = :shif, housing_levy = :housing, taxable_pay = :taxablePay,
                       tax_charged = :tax, personal_relief = :relief, paye = :paye, other_deductions = :other,
                       net_pay = :net, employer_nssf = :erNssf, employer_housing = :erHousing, nita = :nita
                WHERE id = :id
                """)
                .param("id", slipId)
                .param("gross", c.grossPay())
                .param("taxableGross", c.taxableGross())
                .param("t1", c.nssfTier1())
                .param("t2", c.nssfTier2())
                .param("shif", c.shif())
                .param("housing", c.housingLevy())
                .param("taxablePay", c.taxablePay())
                .param("tax", c.taxCharged())
                .param("relief", c.personalRelief())
                .param("paye", c.paye())
                .param("other", c.otherDeductions())
                .param("net", c.netPay())
                .param("erNssf", c.employerNssf())
                .param("erHousing", c.employerHousing())
                .param("nita", c.nita())
                .update();
    }

    private void recompute(UUID slipId, LocalDate period) {
        LocalDate end = period.plusMonths(1).minusDays(1);
        var calc = lines(slipId).stream().map(l -> new PayCalculator.Line(l.kind(), l.amount(), l.taxable())).toList();
        String country = jdbc.sql("SELECT country_code FROM payslips WHERE id = :id").param("id", slipId)
                .query(String.class).single();
        if (country.equals("KE")) {
            store(slipId, PayCalculator.compute(calc, pay.ratesOn(end).toRates()));
        } else {
            int people = jdbc.sql("""
                    SELECT count(*) FROM payslips WHERE run_id = (SELECT run_id FROM payslips WHERE id = :id)
                    """).param("id", slipId).query(Integer.class).single();
            store(slipId, GeneralPayCalculator.compute(calc, countryRates.ratesOn(country, end).toRates(), people));
        }
    }

    static int workingDays(LocalDate from, LocalDate to, Set<LocalDate> holidays) {
        int n = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY && !holidays.contains(d)) {
                n++;
            }
        }
        return n;
    }

    /** Working days of approved unpaid leave within the dates. */
    private BigDecimal unpaidLeaveDays(UUID staffId, LocalDate from, LocalDate to, Set<LocalDate> holidays) {
        int n = 0;
        for (var span : jdbc.sql("""
                SELECT greatest(r.start_date, :from) AS s, least(r.end_date, :to) AS e
                FROM leave_requests r JOIN leave_types t ON t.id = r.leave_type_id
                WHERE r.staff_id = :staff AND r.status = 'APPROVED' AND NOT t.is_paid
                  AND r.start_date <= :to AND r.end_date >= :from
                """)
                .param("staff", staffId)
                .param("from", from)
                .param("to", to)
                .query((rs, i) -> new LocalDate[] {rs.getObject("s", LocalDate.class), rs.getObject("e", LocalDate.class)})
                .list()) {
            n += workingDays(span[0], span[1], holidays);
        }
        return BigDecimal.valueOf(n);
    }

    public record LineRequest(@NotBlank String kind, @NotBlank String name, @NotNull BigDecimal amount,
            Boolean taxable) {
    }

    /** Adds a one-off line to a draft payslip: overtime, a bonus, an advance recovered. */
    @PostMapping("/payslips/{id}/lines")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    public SlipDetail addLine(@PathVariable UUID id, @Valid @RequestBody LineRequest r) {
        Slip s = slip(id);
        Run run = draft(s.runId());
        if (!Set.of("EARNING", "DEDUCTION").contains(r.kind())) {
            throw unprocessable("A line is an EARNING or a DEDUCTION");
        }
        if (r.amount().signum() <= 0) {
            throw unprocessable("The amount must be more than zero");
        }
        jdbc.sql("""
                INSERT INTO payslip_lines (tenant_id, payslip_id, kind, name, amount, taxable, source)
                VALUES (:tenant, :slip, :kind, :name, :amount, :taxable, 'ONE_OFF')
                """)
                .param("tenant", TenantContext.require())
                .param("slip", id)
                .param("kind", r.kind())
                .param("name", r.name().trim())
                .param("amount", PayCalculator.money(r.amount()))
                .param("taxable", r.kind().equals("DEDUCTION") || r.taxable() == null || r.taxable())
                .update();
        recompute(id, run.period());
        return payslip(id);
    }

    @DeleteMapping("/payslips/{id}/lines/{lineId}")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    public SlipDetail deleteLine(@PathVariable UUID id, @PathVariable long lineId) {
        Slip s = slip(id);
        Run run = draft(s.runId());
        int n = jdbc.sql("DELETE FROM payslip_lines WHERE id = :line AND payslip_id = :slip AND source = 'ONE_OFF'")
                .param("line", lineId)
                .param("slip", id)
                .update();
        if (n == 0) {
            throw unprocessable("Only one-off lines can be removed; change pay terms for the rest");
        }
        recompute(id, run.period());
        return payslip(id);
    }

    // -----------------------------------------------------------------------------
    // Approving and paying
    // -----------------------------------------------------------------------------

    /** Approves the run and posts it to the ledger, dated the last day of the month paid. */
    @PostMapping("/runs/{id}/approve")
    @PreAuthorize("hasAuthority('payroll.approve')")
    @Transactional
    public RunDetail approve(@PathVariable UUID id) {
        Run r = draft(id);
        if (r.people() == 0) {
            throw unprocessable("There is nobody on this run");
        }
        if (slips(id).stream().anyMatch(s -> s.netPay().signum() < 0)) {
            throw unprocessable("Someone's net pay is negative; reduce their deductions first");
        }
        UUID e = r.legalEntityId();
        String month = r.period().format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.UK));
        List<DraftLine> lines = new ArrayList<>();
        add(lines, e, "SALARIES", "Gross pay " + month, r.grossPay(), true);
        add(lines, e, "EMPLOYER_CONTRIBUTIONS", "Employer NSSF, housing levy and NITA " + month,
                r.employerNssf().add(r.employerHousing()).add(r.nita()), true);
        add(lines, e, "EMPLOYER_CONTRIBUTIONS", "Employer contributions and levies " + month, r.statutoryEmployer(),
                true);
        add(lines, e, "STATUTORY_PAYABLE", "Social security and levies, employee and employer " + month,
                r.statutoryEmployee().add(r.statutoryEmployer()), false);
        add(lines, e, "PAYE_PAYABLE", "PAYE " + month, r.paye(), false);
        add(lines, e, "NSSF_PAYABLE", "NSSF employee and employer " + month, r.nssf().add(r.employerNssf()), false);
        add(lines, e, "SHIF_PAYABLE", "SHIF " + month, r.shif(), false);
        add(lines, e, "HOUSING_LEVY_PAYABLE", "Housing levy employee and employer " + month,
                r.housingLevy().add(r.employerHousing()), false);
        add(lines, e, "NITA_PAYABLE", "NITA " + month, r.nita(), false);
        add(lines, e, "PAYROLL_DEDUCTIONS", "Other deductions " + month, r.otherDeductions(), false);
        add(lines, e, "NET_PAY_PAYABLE", "Net salaries " + month, r.netPay(), false);
        var posted = ledger.post(new LedgerService.JournalDraft(e, r.period().plusMonths(1).minusDays(1),
                "Payroll " + r.number(), "PAYROLL", id, null, lines));
        jdbc.sql("""
                UPDATE payroll_runs SET status = 'APPROVED', journal_entry_id = :je, approved_by = :user,
                       approved_at = now()
                WHERE id = :id
                """)
                .param("id", id)
                .param("je", posted.id())
                .param("user", AuthenticatedUser.userId())
                .update();
        audit.record(AuthenticatedUser.userId(), "PAYROLL_APPROVED", "payroll_run", id,
                Map.of("number", r.number(), "journal", posted.number(), "people", String.valueOf(r.people())));
        return get(id);
    }

    private void add(List<DraftLine> lines, UUID entity, String key, String description, BigDecimal amount, boolean debit) {
        if (amount.signum() == 0) {
            return;
        }
        UUID account = accounts.requireSystem(entity, key).id();
        lines.add(debit ? DraftLine.debit(account, null, description, amount)
                : DraftLine.credit(account, null, description, amount));
    }

    public record PaymentRequest(@NotNull UUID bankAccountId, @NotNull LocalDate paidOn, String reference) {
    }

    /** Records that net salaries were paid from a bank or M-PESA account. */
    @PostMapping("/runs/{id}/pay")
    @PreAuthorize("hasAuthority('payroll.approve')")
    @Transactional
    public RunDetail pay(@PathVariable UUID id, @Valid @RequestBody PaymentRequest req) {
        Run r = run(id);
        if (!r.status().equals("APPROVED")) {
            throw unprocessable(r.status().equals("PAID") ? "This run is already paid" : "Approve the run before paying it");
        }
        var bank = accounts.requireActiveInEntity(req.bankAccountId(), r.legalEntityId());
        if (!bank.isBank()) {
            throw unprocessable(bank.name() + " is not a bank, M-PESA or cash account");
        }
        String memo = "Salaries " + r.number() + (PayController.blankToNull(req.reference()) != null ? " · " + req.reference().trim() : "");
        var posted = ledger.post(new LedgerService.JournalDraft(r.legalEntityId(), req.paidOn(), memo, "PAYROLL_PAYMENT", id,
                null, List.of(DraftLine.debit(accounts.requireSystem(r.legalEntityId(), "NET_PAY_PAYABLE").id(), null,
                                "Net salaries " + r.number(), r.netPay()),
                        DraftLine.credit(bank.id(), null, memo, r.netPay()))));
        jdbc.sql("UPDATE payroll_runs SET status = 'PAID', payment_entry_id = :je, paid_on = :paid WHERE id = :id")
                .param("id", id)
                .param("je", posted.id())
                .param("paid", req.paidOn())
                .update();
        return get(id);
    }

    // -----------------------------------------------------------------------------
    // Returns and payment files
    // -----------------------------------------------------------------------------

    /**
     * Files for the month's returns and payments, as CSV: PAYE (the columns of KRA's P10
     * employee sheet), NSSF, SHIF, housing levy, and the bank or M-PESA payment list.
     */
    @GetMapping("/runs/{id}/files/{kind}.csv")
    @PreAuthorize("hasAuthority('payroll.read')")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> file(@PathVariable UUID id, @PathVariable String kind) {
        Run r = run(id);
        List<Slip> slips = slips(id);
        List<List<String>> rows = new ArrayList<>();
        String country = entities.require(r.legalEntityId()).countryCode();
        if (!country.equals("KE")) {
            generalFile(kind, slips, rows);
        } else switch (kind) {
            case "paye" -> {
                rows.add(List.of("PIN of employee", "Name of employee", "Residential status", "Type of employee",
                        "Basic salary", "Other taxable pay", "Non-taxable pay", "Gross pay", "NSSF (employee)", "SHIF",
                        "Housing levy (employee)", "Taxable pay", "Tax charged", "Personal relief", "PAYE"));
                for (Slip s : slips) {
                    BigDecimal basic = lines(s.id()).stream().filter(l -> l.source().equals("BASIC") || l.source().equals("HOURS"))
                            .map(SlipLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
                    rows.add(List.of(nz(s.kraPin()), s.staffName(), "Resident", "Primary Employee", m(basic),
                            m(s.taxableGross().subtract(basic)), m(s.grossPay().subtract(s.taxableGross())), m(s.grossPay()),
                            m(s.nssfTier1().add(s.nssfTier2())), m(s.shif()), m(s.housingLevy()), m(s.taxablePay()),
                            m(s.taxCharged()), m(s.personalRelief()), m(s.paye())));
                }
            }
            case "nssf" -> {
                rows.add(List.of("NSSF number", "ID number", "KRA PIN", "Name", "Pensionable pay", "Tier I employee",
                        "Tier II employee", "Employer", "Total"));
                for (Slip s : slips) {
                    BigDecimal ee = s.nssfTier1().add(s.nssfTier2());
                    rows.add(List.of(nz(s.nssfNumber()), nz(s.nationalId()), nz(s.kraPin()), s.staffName(), m(s.taxableGross()),
                            m(s.nssfTier1()), m(s.nssfTier2()), m(s.employerNssf()), m(ee.add(s.employerNssf()))));
                }
            }
            case "shif" -> {
                rows.add(List.of("SHIF number", "ID number", "KRA PIN", "Name", "Gross pay", "SHIF contribution"));
                for (Slip s : slips) {
                    rows.add(List.of(nz(s.shifNumber()), nz(s.nationalId()), nz(s.kraPin()), s.staffName(),
                            m(s.taxableGross()), m(s.shif())));
                }
            }
            case "housing" -> {
                rows.add(List.of("KRA PIN", "ID number", "Name", "Gross pay", "Employee levy", "Employer levy", "Total"));
                for (Slip s : slips) {
                    rows.add(List.of(nz(s.kraPin()), nz(s.nationalId()), s.staffName(), m(s.taxableGross()),
                            m(s.housingLevy()), m(s.employerHousing()), m(s.housingLevy().add(s.employerHousing()))));
                }
            }
            case "payments" -> {
                rows.add(List.of("Staff number", "Name", "Method", "Pay to", "Net pay"));
                for (Slip s : slips) {
                    rows.add(List.of(s.staffCode(), s.staffName(), s.paymentMethod(), nz(s.payTo()), m(s.netPay())));
                }
            }
            default -> throw new ApiException(HttpStatus.NOT_FOUND, "Unknown file " + kind);
        }
        StringBuilder csv = new StringBuilder();
        for (List<String> row : rows) {
            csv.append(String.join(",", row.stream().map(PayrollRunController::csv).toList())).append("\r\n");
        }
        String name = r.number() + "-" + kind + ".csv";
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Return files outside Kenya: income tax per person, each contribution per person, and the
     * payment list. The columns are general; the tax authority's own template may differ.
     */
    private void generalFile(String kind, List<Slip> slips, List<List<String>> rows) {
        switch (kind) {
            case "paye" -> {
                rows.add(List.of("Tax number", "ID number", "Name", "Gross pay", "Taxable earnings", "Taxable pay",
                        "Tax charged", "Relief", "Income tax"));
                for (Slip s : slips) {
                    rows.add(List.of(nz(s.kraPin()), nz(s.nationalId()), s.staffName(), m(s.grossPay()),
                            m(s.taxableGross()), m(s.taxablePay()), m(s.taxCharged()), m(s.personalRelief()),
                            m(s.paye())));
                }
            }
            case "contributions" -> {
                rows.add(List.of("Contribution", "Social security number", "ID number", "Name", "Pay it is on",
                        "Employee", "Employer", "Total"));
                for (Slip s : slips) {
                    for (var a : json.readValue(s.statutory(), GeneralPayCalculator.Amount[].class)) {
                        rows.add(List.of(a.label(), nz(s.nssfNumber()), nz(s.nationalId()), s.staffName(), m(a.base()),
                                m(a.employee()), m(a.employer()), m(a.employee().add(a.employer()))));
                    }
                }
            }
            case "payments" -> {
                rows.add(List.of("Staff number", "Name", "Method", "Pay to", "Net pay"));
                for (Slip s : slips) {
                    rows.add(List.of(s.staffCode(), s.staffName(), s.paymentMethod(), nz(s.payTo()), m(s.netPay())));
                }
            }
            default -> throw new ApiException(HttpStatus.NOT_FOUND, "Unknown file " + kind);
        }
    }

    private static String csv(String v) {
        if (v.contains(",") || v.contains("\"") || v.contains("\n")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        // Keep spreadsheets from treating text as a formula.
        if (!v.isEmpty() && "=+-@".indexOf(v.charAt(0)) >= 0 && !v.matches("^-?[0-9.]+$")) {
            return "'" + v;
        }
        return v;
    }

    private static String m(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    static String monthName(LocalDate period) {
        return YearMonth.from(period).format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.UK));
    }
}
