package ke.nexusprism.erp.payroll;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

/** Employees' pay terms, their recurring allowances and deductions, and the statutory rates. */
@RestController
@RequestMapping("/api/v1/payroll")
public class PayController {

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final ObjectMapper json;

    public PayController(JdbcClient jdbc, AuditService audit, ObjectMapper json) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.json = json;
    }

    static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // -----------------------------------------------------------------------------
    // Pay terms
    // -----------------------------------------------------------------------------

    public record PayRow(UUID staffId, String code, String name, String employmentType, String department,
            boolean isActive, boolean configured, String payBasis, BigDecimal basicSalary, BigDecimal hourlyRate,
            String paymentMethod, Boolean onPayroll, BigDecimal recurringEarnings, BigDecimal recurringDeductions) {
    }

    /** Everyone in a company with their pay terms, or a gap where none are set. */
    @GetMapping("/employees")
    @PreAuthorize("hasAuthority('payroll.read')")
    @Transactional(readOnly = true)
    public List<PayRow> list(@RequestParam UUID entityId) {
        return jdbc.sql("""
                SELECT s.id AS staff_id, s.code, s.name, s.employment_type, s.department, s.is_active,
                       p.staff_id IS NOT NULL AS configured, p.pay_basis, p.basic_salary, p.hourly_rate,
                       p.payment_method, p.on_payroll,
                       coalesce((SELECT sum(amount) FROM staff_pay_items i WHERE i.staff_id = s.id AND i.kind = 'EARNING'
                                 AND i.from_month <= date_trunc('month', current_date)
                                 AND (i.to_month IS NULL OR i.to_month >= date_trunc('month', current_date))), 0)
                           AS recurring_earnings,
                       coalesce((SELECT sum(amount) FROM staff_pay_items i WHERE i.staff_id = s.id AND i.kind = 'DEDUCTION'
                                 AND i.from_month <= date_trunc('month', current_date)
                                 AND (i.to_month IS NULL OR i.to_month >= date_trunc('month', current_date))), 0)
                           AS recurring_deductions
                FROM staff s LEFT JOIN staff_pay p ON p.staff_id = s.id
                WHERE s.legal_entity_id = :entity AND (s.is_active OR p.staff_id IS NOT NULL)
                ORDER BY s.is_active DESC, s.name
                """)
                .param("entity", entityId)
                .query(PayRow.class)
                .list();
    }

    public record Pay(UUID staffId, String payBasis, BigDecimal basicSalary, BigDecimal hourlyRate,
            String paymentMethod, String bankName, String bankBranch, String bankAccount, String mpesaPhone,
            boolean onPayroll) {
    }

    public record PayItem(UUID id, String kind, String name, BigDecimal amount, boolean taxable, LocalDate fromMonth,
            LocalDate toMonth) {
    }

    public record PayDetail(UUID staffId, String code, String name, String employmentType, Pay pay,
            List<PayItem> items) {
    }

    public record PayRequest(@NotBlank String payBasis, BigDecimal basicSalary, BigDecimal hourlyRate,
            @NotBlank String paymentMethod, String bankName, String bankBranch, String bankAccount,
            String mpesaPhone, Boolean onPayroll) {
    }

    private record StaffRef(UUID id, UUID legalEntityId, String code, String name, String employmentType) {
    }

    private StaffRef staff(UUID id) {
        return jdbc.sql("SELECT id, legal_entity_id, code, name, employment_type FROM staff WHERE id = :id")
                .param("id", id)
                .query(StaffRef.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Employee not found"));
    }

    @GetMapping("/employees/{staffId}")
    @PreAuthorize("hasAuthority('payroll.read')")
    @Transactional(readOnly = true)
    public PayDetail get(@PathVariable UUID staffId) {
        StaffRef s = staff(staffId);
        Pay pay = jdbc.sql("""
                SELECT staff_id, pay_basis, basic_salary, hourly_rate, payment_method, bank_name, bank_branch,
                       bank_account, mpesa_phone, on_payroll
                FROM staff_pay WHERE staff_id = :id
                """)
                .param("id", staffId)
                .query(Pay.class)
                .optional()
                .orElse(null);
        List<PayItem> items = jdbc.sql("""
                SELECT id, kind, name, amount, taxable, from_month, to_month FROM staff_pay_items
                WHERE staff_id = :id ORDER BY kind, from_month DESC, name
                """)
                .param("id", staffId)
                .query(PayItem.class)
                .list();
        return new PayDetail(s.id(), s.code(), s.name(), s.employmentType(), pay, items);
    }

    @PutMapping("/employees/{staffId}")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    public PayDetail setPay(@PathVariable UUID staffId, @Valid @RequestBody PayRequest r) {
        StaffRef s = staff(staffId);
        if (s.employmentType().equals("CONSULTANT")) {
            throw unprocessable("Consultants invoice for their work and are not paid through payroll");
        }
        if (!Set.of("MONTHLY", "HOURLY").contains(r.payBasis())) {
            throw unprocessable("Pay is MONTHLY (a salary) or HOURLY (approved timesheet hours)");
        }
        if (r.payBasis().equals("MONTHLY") && (r.basicSalary() == null || r.basicSalary().signum() <= 0)) {
            throw unprocessable("Enter the monthly basic salary");
        }
        if (r.payBasis().equals("HOURLY") && (r.hourlyRate() == null || r.hourlyRate().signum() <= 0)) {
            throw unprocessable("Enter the hourly rate");
        }
        switch (r.paymentMethod()) {
            case "BANK" -> {
                if (blankToNull(r.bankName()) == null || blankToNull(r.bankAccount()) == null) {
                    throw unprocessable("Enter the bank and account number for bank transfers");
                }
            }
            case "MPESA" -> {
                if (r.mpesaPhone() == null || !r.mpesaPhone().replaceAll("[\\s-]", "").matches("^(\\+?254|0)[17][0-9]{8}$")) {
                    throw unprocessable("Enter an M-PESA number such as 0712 345 678");
                }
            }
            case "CASH" -> { }
            default -> throw unprocessable("Pay by BANK, MPESA or CASH");
        }
        jdbc.sql("""
                INSERT INTO staff_pay (staff_id, tenant_id, legal_entity_id, pay_basis, basic_salary, hourly_rate,
                    payment_method, bank_name, bank_branch, bank_account, mpesa_phone, on_payroll)
                VALUES (:staff, :tenant, :entity, :basis, :salary, :rate, :method, :bank, :branch, :account, :phone,
                    :onPayroll)
                ON CONFLICT (staff_id) DO UPDATE SET pay_basis = EXCLUDED.pay_basis,
                    basic_salary = EXCLUDED.basic_salary, hourly_rate = EXCLUDED.hourly_rate,
                    payment_method = EXCLUDED.payment_method, bank_name = EXCLUDED.bank_name,
                    bank_branch = EXCLUDED.bank_branch, bank_account = EXCLUDED.bank_account,
                    mpesa_phone = EXCLUDED.mpesa_phone, on_payroll = EXCLUDED.on_payroll, updated_at = now()
                """)
                .param("staff", staffId)
                .param("tenant", TenantContext.require())
                .param("entity", s.legalEntityId())
                .param("basis", r.payBasis())
                .param("salary", r.payBasis().equals("MONTHLY") ? r.basicSalary() : null)
                .param("rate", r.payBasis().equals("HOURLY") ? r.hourlyRate() : r.hourlyRate())
                .param("method", r.paymentMethod())
                .param("bank", r.paymentMethod().equals("BANK") ? blankToNull(r.bankName()) : null)
                .param("branch", r.paymentMethod().equals("BANK") ? blankToNull(r.bankBranch()) : null)
                .param("account", r.paymentMethod().equals("BANK") ? blankToNull(r.bankAccount()) : null)
                .param("phone", r.paymentMethod().equals("MPESA") ? blankToNull(r.mpesaPhone()) : null)
                .param("onPayroll", r.onPayroll() == null || r.onPayroll())
                .update();
        // Pay changes are sensitive: keep who changed them, not the amounts.
        audit.record(AuthenticatedUser.userId(), "PAY_TERMS_CHANGED", "staff", staffId, Map.of("code", s.code()));
        return get(staffId);
    }

    public record PayItemRequest(@NotBlank String kind, @NotBlank String name, @NotNull BigDecimal amount,
            Boolean taxable, @NotNull LocalDate fromMonth, LocalDate toMonth) {
    }

    @PostMapping("/employees/{staffId}/items")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    public PayDetail addItem(@PathVariable UUID staffId, @Valid @RequestBody PayItemRequest r) {
        StaffRef s = staff(staffId);
        validate(r);
        jdbc.sql("""
                INSERT INTO staff_pay_items (tenant_id, legal_entity_id, staff_id, kind, name, amount, taxable,
                    from_month, to_month)
                VALUES (:tenant, :entity, :staff, :kind, :name, :amount, :taxable, :from, :to)
                """)
                .param("tenant", TenantContext.require())
                .param("entity", s.legalEntityId())
                .param("staff", staffId)
                .params(itemParams(r))
                .update();
        return get(staffId);
    }

    @PutMapping("/employees/{staffId}/items/{itemId}")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    public PayDetail updateItem(@PathVariable UUID staffId, @PathVariable UUID itemId,
            @Valid @RequestBody PayItemRequest r) {
        validate(r);
        int n = jdbc.sql("""
                UPDATE staff_pay_items SET kind = :kind, name = :name, amount = :amount, taxable = :taxable,
                       from_month = :from, to_month = :to
                WHERE id = :id AND staff_id = :staff
                """)
                .param("id", itemId)
                .param("staff", staffId)
                .params(itemParams(r))
                .update();
        if (n == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Pay item not found");
        }
        return get(staffId);
    }

    @DeleteMapping("/employees/{staffId}/items/{itemId}")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    public PayDetail deleteItem(@PathVariable UUID staffId, @PathVariable UUID itemId) {
        jdbc.sql("DELETE FROM staff_pay_items WHERE id = :id AND staff_id = :staff")
                .param("id", itemId)
                .param("staff", staffId)
                .update();
        return get(staffId);
    }

    private static void validate(PayItemRequest r) {
        if (!Set.of("EARNING", "DEDUCTION").contains(r.kind())) {
            throw unprocessable("A pay item is an EARNING or a DEDUCTION");
        }
        if (r.amount().signum() <= 0) {
            throw unprocessable("The amount must be more than zero");
        }
        if (r.toMonth() != null && r.toMonth().withDayOfMonth(1).isBefore(r.fromMonth().withDayOfMonth(1))) {
            throw unprocessable("The last month is before the first");
        }
    }

    private static Map<String, Object> itemParams(PayItemRequest r) {
        var m = new java.util.HashMap<String, Object>();
        m.put("kind", r.kind());
        m.put("name", r.name().trim());
        m.put("amount", r.amount());
        m.put("taxable", r.kind().equals("DEDUCTION") || r.taxable() == null || r.taxable());
        m.put("from", r.fromMonth().withDayOfMonth(1));
        m.put("to", r.toMonth() == null ? null : r.toMonth().withDayOfMonth(1));
        return m;
    }

    // -----------------------------------------------------------------------------
    // Statutory rates
    // -----------------------------------------------------------------------------

    public record RateRow(LocalDate effectiveFrom, List<PayCalculator.Band> payeBands, BigDecimal personalRelief,
            BigDecimal nssfRate, BigDecimal nssfLowerLimit, BigDecimal nssfUpperLimit, BigDecimal shifRate,
            BigDecimal shifMinimum, BigDecimal housingRate, BigDecimal nitaPerHead, String notes) {

        PayCalculator.Rates toRates() {
            return new PayCalculator.Rates(payeBands, personalRelief, nssfRate, nssfLowerLimit, nssfUpperLimit,
                    shifRate, shifMinimum, housingRate, nitaPerHead);
        }
    }

    private static final String RATE_SQL = """
            SELECT effective_from, paye_bands::text AS bands, personal_relief, nssf_rate, nssf_lower_limit,
                   nssf_upper_limit, shif_rate, shif_minimum, housing_rate, nita_per_head, notes
            FROM payroll_rates
            """;

    private RateRow mapRate(java.sql.ResultSet rs) throws java.sql.SQLException {
        List<PayCalculator.Band> bands = List.of(json.readValue(rs.getString("bands"), PayCalculator.Band[].class));
        return new RateRow(rs.getObject("effective_from", LocalDate.class), bands, rs.getBigDecimal("personal_relief"),
                rs.getBigDecimal("nssf_rate"), rs.getBigDecimal("nssf_lower_limit"), rs.getBigDecimal("nssf_upper_limit"),
                rs.getBigDecimal("shif_rate"), rs.getBigDecimal("shif_minimum"), rs.getBigDecimal("housing_rate"),
                rs.getBigDecimal("nita_per_head"), rs.getString("notes"));
    }

    @GetMapping("/rates")
    @PreAuthorize("hasAuthority('payroll.read')")
    @Transactional(readOnly = true)
    public List<RateRow> rates() {
        return jdbc.sql(RATE_SQL + " ORDER BY effective_from DESC").query((rs, n) -> mapRate(rs)).list();
    }

    /** The rates in force on a day: the latest row that took effect on or before it. */
    RateRow ratesOn(LocalDate day) {
        return jdbc.sql(RATE_SQL + " WHERE effective_from <= :day ORDER BY effective_from DESC LIMIT 1")
                .param("day", day)
                .query((rs, n) -> mapRate(rs))
                .optional()
                .orElseThrow(() -> unprocessable("No statutory rates are in force on " + day
                        + ". Add them under Payroll > Statutory rates."));
    }

    /** Adds rates taking effect on a date, or corrects the ones already set for that date. */
    @PostMapping("/rates")
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    public List<RateRow> saveRates(@Valid @RequestBody RateRow r) {
        if (r.effectiveFrom() == null || r.payeBands() == null || r.payeBands().isEmpty()) {
            throw unprocessable("Give the date the rates take effect and the PAYE bands");
        }
        BigDecimal last = BigDecimal.ZERO;
        for (int i = 0; i < r.payeBands().size(); i++) {
            var b = r.payeBands().get(i);
            boolean top = i == r.payeBands().size() - 1;
            if (b.rate() == null || b.rate().signum() < 0 || b.rate().compareTo(BigDecimal.valueOf(100)) > 0) {
                throw unprocessable("Each band needs a rate between 0 and 100 percent");
            }
            if (top != (b.upTo() == null) || (b.upTo() != null && b.upTo().compareTo(last) <= 0)) {
                throw unprocessable("Bands go up in order, and only the last has no upper limit");
            }
            if (b.upTo() != null) {
                last = b.upTo();
            }
        }
        for (BigDecimal v : List.of(nz(r.personalRelief()), nz(r.nssfRate()), nz(r.nssfLowerLimit()),
                nz(r.nssfUpperLimit()), nz(r.shifRate()), nz(r.shifMinimum()), nz(r.housingRate()), nz(r.nitaPerHead()))) {
            if (v.signum() < 0) {
                throw unprocessable("Rates and amounts cannot be negative");
            }
        }
        if (nz(r.nssfUpperLimit()).compareTo(nz(r.nssfLowerLimit())) < 0) {
            throw unprocessable("The NSSF upper earnings limit is below the lower one");
        }
        Integer used = jdbc.sql("""
                SELECT count(*) FROM payroll_runs WHERE status <> 'DRAFT'
                  AND (period + interval '1 month' - interval '1 day')::date >= :from
                """)
                .param("from", r.effectiveFrom())
                .query(Integer.class)
                .single();
        jdbc.sql("""
                INSERT INTO payroll_rates (tenant_id, effective_from, paye_bands, personal_relief, nssf_rate,
                    nssf_lower_limit, nssf_upper_limit, shif_rate, shif_minimum, housing_rate, nita_per_head, notes)
                VALUES (:tenant, :from, CAST(:bands AS jsonb), :relief, :nssf, :lel, :uel, :shif, :shifMin, :housing,
                    :nita, :notes)
                ON CONFLICT (tenant_id, effective_from) DO UPDATE SET paye_bands = EXCLUDED.paye_bands,
                    personal_relief = EXCLUDED.personal_relief, nssf_rate = EXCLUDED.nssf_rate,
                    nssf_lower_limit = EXCLUDED.nssf_lower_limit, nssf_upper_limit = EXCLUDED.nssf_upper_limit,
                    shif_rate = EXCLUDED.shif_rate, shif_minimum = EXCLUDED.shif_minimum,
                    housing_rate = EXCLUDED.housing_rate, nita_per_head = EXCLUDED.nita_per_head, notes = EXCLUDED.notes
                """)
                .param("tenant", TenantContext.require())
                .param("from", r.effectiveFrom())
                .param("bands", json.writeValueAsString(r.payeBands()))
                .param("relief", nz(r.personalRelief()))
                .param("nssf", nz(r.nssfRate()))
                .param("lel", nz(r.nssfLowerLimit()))
                .param("uel", nz(r.nssfUpperLimit()))
                .param("shif", nz(r.shifRate()))
                .param("shifMin", nz(r.shifMinimum()))
                .param("housing", nz(r.housingRate()))
                .param("nita", nz(r.nitaPerHead()))
                .param("notes", blankToNull(r.notes()))
                .update();
        audit.record(AuthenticatedUser.userId(), "PAYROLL_RATES_SAVED", "payroll_rates", null,
                Map.of("effectiveFrom", r.effectiveFrom().toString(), "approvedRunsAffected", String.valueOf(used)));
        return rates();
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
