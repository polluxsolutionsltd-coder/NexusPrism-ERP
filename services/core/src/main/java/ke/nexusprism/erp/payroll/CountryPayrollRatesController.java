package ke.nexusprism.erp.payroll;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.countries.CountryPacks;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

/**
 * Statutory payroll rates for countries other than Kenya (Kenya's are under
 * {@code /api/v1/payroll/rates}): income tax bands, relief, and the contributions and levies.
 */
@RestController
@RequestMapping("/api/v1/payroll/country-rates")
public class CountryPayrollRatesController {

    private static final Set<String> BASES = Set.of("GROSS", "TAXABLE", "NET");

    private final JdbcClient jdbc;
    private final AuditService audit;
    private final ObjectMapper json;

    public CountryPayrollRatesController(JdbcClient jdbc, AuditService audit, ObjectMapper json) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.json = json;
    }

    public record RateRow(String countryCode, LocalDate effectiveFrom, List<PayCalculator.Band> payeBands,
            BigDecimal personalRelief, List<GeneralPayCalculator.Contribution> contributions, String notes) {

        GeneralPayCalculator.Rates toRates() {
            return new GeneralPayCalculator.Rates(payeBands, personalRelief, contributions);
        }
    }

    private static final String SQL = """
            SELECT country_code, effective_from, paye_bands::text AS bands, personal_relief,
                   contributions::text AS contributions, notes
            FROM payroll_country_rates
            """;

    private RateRow map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RateRow(rs.getString("country_code"), rs.getObject("effective_from", LocalDate.class),
                List.of(json.readValue(rs.getString("bands"), PayCalculator.Band[].class)),
                rs.getBigDecimal("personal_relief"),
                List.of(json.readValue(rs.getString("contributions"), GeneralPayCalculator.Contribution[].class)),
                rs.getString("notes"));
    }

    private static String country(String code) {
        String c = code == null ? "" : code.trim().toUpperCase();
        if (!CountryPacks.known(c) || c.equals("KE")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Choose a country other than Kenya that the ERP has a pack for");
        }
        return c;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('payroll.read')")
    @Transactional(readOnly = true)
    public List<RateRow> list(@RequestParam String country) {
        return jdbc.sql(SQL + " WHERE country_code = :c ORDER BY effective_from DESC")
                .param("c", country(country))
                .query((rs, n) -> map(rs))
                .list();
    }

    /** The rates for a country in force on a day. */
    public RateRow ratesOn(String country, LocalDate day) {
        return jdbc.sql(SQL + " WHERE country_code = :c AND effective_from <= :day ORDER BY effective_from DESC LIMIT 1")
                .param("c", country)
                .param("day", day)
                .query((rs, n) -> map(rs))
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "No statutory rates for "
                        + CountryPacks.of(country).name() + " are in force on " + day
                        + ". Add them under Payroll > Statutory rates."));
    }

    /** Adds a country's rates taking effect on a date, or corrects the ones already set for it. */
    @PostMapping
    @PreAuthorize("hasAuthority('payroll.manage')")
    @Transactional
    public List<RateRow> save(@RequestBody RateRow r) {
        String c = country(r.countryCode());
        if (r.effectiveFrom() == null || r.payeBands() == null || r.payeBands().isEmpty()) {
            throw unprocessable("Give the date the rates take effect and the income tax bands");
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
        List<GeneralPayCalculator.Contribution> contributions = r.contributions() == null ? List.of() : r.contributions();
        for (var k : contributions) {
            if (k.code() == null || !k.code().matches("[A-Z0-9_]{2,20}") || k.label() == null || k.label().isBlank()) {
                throw unprocessable("Each contribution needs a short code in capitals and a name");
            }
            if (!BASES.contains(k.base())) {
                throw unprocessable(k.label() + ": the base is GROSS, TAXABLE or NET");
            }
            for (BigDecimal v : new BigDecimal[] {k.employeeRate(), k.employerRate()}) {
                if (v == null || v.signum() < 0 || v.compareTo(BigDecimal.valueOf(100)) > 0) {
                    throw unprocessable(k.label() + ": rates are percentages between 0 and 100");
                }
            }
            if ("NET".equals(k.base()) && k.deductible()) {
                throw unprocessable(k.label() + ": a contribution on net pay cannot come off pay before tax");
            }
        }
        if (contributions.stream().map(GeneralPayCalculator.Contribution::code).distinct().count() != contributions.size()) {
            throw unprocessable("Each contribution needs its own code");
        }
        BigDecimal relief = r.personalRelief() == null ? BigDecimal.ZERO : r.personalRelief();
        if (relief.signum() < 0) {
            throw unprocessable("The relief cannot be negative");
        }
        jdbc.sql("""
                INSERT INTO payroll_country_rates (tenant_id, country_code, effective_from, paye_bands, personal_relief,
                    contributions, notes)
                VALUES (:tenant, :c, :from, CAST(:bands AS jsonb), :relief, CAST(:contributions AS jsonb), :notes)
                ON CONFLICT (tenant_id, country_code, effective_from) DO UPDATE SET paye_bands = EXCLUDED.paye_bands,
                    personal_relief = EXCLUDED.personal_relief, contributions = EXCLUDED.contributions,
                    notes = EXCLUDED.notes
                """)
                .param("tenant", TenantContext.require())
                .param("c", c)
                .param("from", r.effectiveFrom())
                .param("bands", json.writeValueAsString(r.payeBands()))
                .param("relief", relief)
                .param("contributions", json.writeValueAsString(contributions))
                .param("notes", r.notes() == null || r.notes().isBlank() ? null : r.notes().trim())
                .update();
        audit.record(AuthenticatedUser.userId(), "PAYROLL_RATES_SAVED", "payroll_country_rates", c,
                Map.of("effectiveFrom", r.effectiveFrom().toString()));
        return list(c);
    }

    private static ApiException unprocessable(String m) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, m);
    }
}
