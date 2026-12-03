package ke.nexusprism.erp.payroll;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Works out one month's Kenyan statutory deductions and net pay from a payslip's earnings and
 * deductions. Pure arithmetic: no database, so it can be checked against worked examples.
 */
public final class PayCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private PayCalculator() {
    }

    /** One PAYE band: income up to {@code upTo} (null for no limit) taxed at {@code rate} percent. */
    public record Band(BigDecimal upTo, BigDecimal rate) {
    }

    public record Rates(List<Band> payeBands, BigDecimal personalRelief, BigDecimal nssfRate, BigDecimal nssfLowerLimit,
            BigDecimal nssfUpperLimit, BigDecimal shifRate, BigDecimal shifMinimum, BigDecimal housingRate,
            BigDecimal nitaPerHead) {
    }

    public record Line(String kind, BigDecimal amount, boolean taxable) {
    }

    public record Result(BigDecimal grossPay, BigDecimal taxableGross, BigDecimal nssfTier1, BigDecimal nssfTier2,
            BigDecimal shif, BigDecimal housingLevy, BigDecimal taxablePay, BigDecimal taxCharged,
            BigDecimal personalRelief, BigDecimal paye, BigDecimal otherDeductions, BigDecimal netPay,
            BigDecimal employerNssf, BigDecimal employerHousing, BigDecimal nita) {

        public BigDecimal nssf() {
            return nssfTier1.add(nssfTier2);
        }
    }

    public static Result compute(List<Line> lines, Rates r) {
        BigDecimal gross = BigDecimal.ZERO;
        BigDecimal taxableGross = BigDecimal.ZERO;
        BigDecimal other = BigDecimal.ZERO;
        for (Line l : lines) {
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

        // NSSF on pensionable pay: tier I up to the lower limit, tier II from there to the upper limit.
        BigDecimal tier1Pay = taxableGross.min(r.nssfLowerLimit());
        BigDecimal tier2Pay = taxableGross.min(r.nssfUpperLimit()).subtract(r.nssfLowerLimit()).max(BigDecimal.ZERO);
        BigDecimal tier1 = percent(tier1Pay, r.nssfRate());
        BigDecimal tier2 = percent(tier2Pay, r.nssfRate());

        BigDecimal shif = taxableGross.signum() == 0 ? money(BigDecimal.ZERO)
                : percent(taxableGross, r.shifRate()).max(money(r.shifMinimum()));
        BigDecimal housing = percent(taxableGross, r.housingRate());

        // NSSF, SHIF and the housing levy are allowable deductions before PAYE.
        BigDecimal taxablePay = taxableGross.subtract(tier1).subtract(tier2).subtract(shif).subtract(housing)
                .max(BigDecimal.ZERO);
        taxablePay = money(taxablePay);
        BigDecimal tax = paye(taxablePay, r.payeBands());
        BigDecimal relief = money(r.personalRelief()).min(tax);
        BigDecimal paye = tax.subtract(relief);

        BigDecimal net = gross.subtract(tier1).subtract(tier2).subtract(shif).subtract(housing).subtract(paye)
                .subtract(other);
        BigDecimal nita = gross.signum() == 0 ? money(BigDecimal.ZERO) : money(r.nitaPerHead());
        return new Result(gross, taxableGross, tier1, tier2, shif, housing, taxablePay, tax, relief, paye, other,
                money(net), tier1.add(tier2), housing, nita);
    }

    /** Tax on monthly taxable pay by the graduated bands, before relief. */
    static BigDecimal paye(BigDecimal taxable, List<Band> bands) {
        BigDecimal tax = BigDecimal.ZERO;
        BigDecimal lower = BigDecimal.ZERO;
        for (Band b : bands) {
            if (taxable.compareTo(lower) <= 0) {
                break;
            }
            BigDecimal top = b.upTo() == null ? taxable : taxable.min(b.upTo());
            tax = tax.add(top.subtract(lower).multiply(b.rate()).divide(HUNDRED, 10, RoundingMode.HALF_UP));
            if (b.upTo() == null) {
                break;
            }
            lower = b.upTo();
        }
        return money(tax);
    }

    private static BigDecimal percent(BigDecimal amount, BigDecimal rate) {
        return money(amount.multiply(rate).divide(HUNDRED, 10, RoundingMode.HALF_UP));
    }

    static BigDecimal money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }
}
