package ke.nexusprism.erp.payroll;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Works out one month's pay for a country other than Kenya: income tax by monthly bands, less
 * any personal relief, and the country's social security contributions and payroll levies,
 * each with an employee and an employer share. Pure arithmetic, like {@link PayCalculator}.
 */
public final class GeneralPayCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private GeneralPayCalculator() {
    }

    /**
     * One contribution or levy. {@code base} is GROSS (all earnings), TAXABLE (taxable
     * earnings) or NET (pay after income tax and the other contributions). With
     * {@code deductible}, the employee's share comes off pay before income tax. {@code cap}
     * limits the pay the rate applies to; {@code minEmployees} limits it to larger employers.
     */
    public record Contribution(String code, String label, BigDecimal employeeRate, BigDecimal employerRate,
            String base, boolean deductible, BigDecimal cap, Integer minEmployees) {
    }

    public record Rates(List<PayCalculator.Band> payeBands, BigDecimal personalRelief,
            List<Contribution> contributions) {
    }

    /** A contribution as worked out on one payslip. */
    public record Amount(String code, String label, BigDecimal base, BigDecimal employee, BigDecimal employer) {
    }

    public record Result(BigDecimal grossPay, BigDecimal taxableGross, BigDecimal taxablePay, BigDecimal taxCharged,
            BigDecimal personalRelief, BigDecimal paye, List<Amount> contributions, BigDecimal statutoryEmployee,
            BigDecimal statutoryEmployer, BigDecimal otherDeductions, BigDecimal netPay) {
    }

    public static Result compute(List<PayCalculator.Line> lines, Rates r, int employees) {
        BigDecimal gross = BigDecimal.ZERO;
        BigDecimal taxableGross = BigDecimal.ZERO;
        BigDecimal other = BigDecimal.ZERO;
        for (PayCalculator.Line l : lines) {
            if (l.kind().equals("EARNING")) {
                gross = gross.add(l.amount());
                if (l.taxable()) {
                    taxableGross = taxableGross.add(l.amount());
                }
            } else {
                other = other.add(l.amount());
            }
        }
        gross = money(gross);
        taxableGross = money(taxableGross);
        other = money(other);

        List<Contribution> applicable = r.contributions().stream()
                .filter(c -> c.minEmployees() == null || employees >= c.minEmployees())
                .toList();
        // Contributions on gross or taxable pay first; those deductible come off before tax.
        List<Amount> amounts = new ArrayList<>();
        BigDecimal deductible = BigDecimal.ZERO;
        BigDecimal employeeTotal = BigDecimal.ZERO;
        for (Contribution c : applicable) {
            if ("NET".equals(c.base())) {
                continue;
            }
            BigDecimal base = "TAXABLE".equals(c.base()) ? taxableGross : gross;
            Amount a = amount(c, base);
            amounts.add(a);
            employeeTotal = employeeTotal.add(a.employee());
            if (c.deductible()) {
                deductible = deductible.add(a.employee());
            }
        }
        BigDecimal taxablePay = money(taxableGross.subtract(deductible).max(BigDecimal.ZERO));
        BigDecimal tax = PayCalculator.paye(taxablePay, r.payeBands());
        BigDecimal relief = money(nz(r.personalRelief())).min(tax);
        BigDecimal paye = tax.subtract(relief);

        // Then those on net pay, such as Rwanda's CBHI.
        BigDecimal net = gross.subtract(paye).subtract(employeeTotal);
        for (Contribution c : applicable) {
            if (!"NET".equals(c.base())) {
                continue;
            }
            Amount a = amount(c, net.max(BigDecimal.ZERO));
            amounts.add(a);
            employeeTotal = employeeTotal.add(a.employee());
        }
        BigDecimal employerTotal = amounts.stream().map(Amount::employer).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal netPay = gross.subtract(paye).subtract(employeeTotal).subtract(other);
        return new Result(gross, taxableGross, taxablePay, tax, relief, paye, List.copyOf(amounts),
                money(employeeTotal), money(employerTotal), other, money(netPay));
    }

    private static Amount amount(Contribution c, BigDecimal pay) {
        BigDecimal base = c.cap() != null && c.cap().signum() > 0 ? pay.min(c.cap()) : pay;
        base = money(base);
        return new Amount(c.code(), c.label(), base, percent(base, nz(c.employeeRate())),
                percent(base, nz(c.employerRate())));
    }

    private static BigDecimal percent(BigDecimal amount, BigDecimal rate) {
        return money(amount.multiply(rate).divide(HUNDRED, 10, RoundingMode.HALF_UP));
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static BigDecimal money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }
}
