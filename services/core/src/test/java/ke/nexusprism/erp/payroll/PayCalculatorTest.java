package ke.nexusprism.erp.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class PayCalculatorTest {

    private static final List<PayCalculator.Band> BANDS = List.of(
            new PayCalculator.Band(new BigDecimal("24000"), new BigDecimal("10")),
            new PayCalculator.Band(new BigDecimal("32333"), new BigDecimal("25")),
            new PayCalculator.Band(new BigDecimal("500000"), new BigDecimal("30")),
            new PayCalculator.Band(new BigDecimal("800000"), new BigDecimal("32.5")),
            new PayCalculator.Band(null, new BigDecimal("35")));

    private static PayCalculator.Rates rates(String lel, String uel) {
        return new PayCalculator.Rates(BANDS, new BigDecimal("2400"), new BigDecimal("6"), new BigDecimal(lel),
                new BigDecimal(uel), new BigDecimal("2.75"), new BigDecimal("300"), new BigDecimal("1.5"),
                new BigDecimal("50"));
    }

    private static final PayCalculator.Rates Y4 = rates("9000", "108000");

    private static PayCalculator.Result salary(String gross, PayCalculator.Rates r) {
        return PayCalculator.compute(List.of(new PayCalculator.Line("EARNING", new BigDecimal(gross), true)), r);
    }

    @Test
    void hundredThousandShillings() {
        var r = salary("100000", Y4);
        assertThat(r.nssfTier1()).isEqualByComparingTo("540");
        assertThat(r.nssfTier2()).isEqualByComparingTo("5460");
        assertThat(r.shif()).isEqualByComparingTo("2750");
        assertThat(r.housingLevy()).isEqualByComparingTo("1500");
        assertThat(r.taxablePay()).isEqualByComparingTo("89750");
        // 24,000 at 10% + 8,333 at 25% + 57,417 at 30%
        assertThat(r.taxCharged()).isEqualByComparingTo("21708.35");
        assertThat(r.paye()).isEqualByComparingTo("19308.35");
        assertThat(r.netPay()).isEqualByComparingTo("70441.65");
        assertThat(r.employerNssf()).isEqualByComparingTo("6000");
        assertThat(r.employerHousing()).isEqualByComparingTo("1500");
        assertThat(r.nita()).isEqualByComparingTo("50");
    }

    @Test
    void lowPayIsCoveredByReliefAndShifHasAFloor() {
        var r = salary("20000", Y4);
        assertThat(r.nssf()).isEqualByComparingTo("1200");
        assertThat(r.shif()).isEqualByComparingTo("550");
        assertThat(r.taxCharged()).isEqualByComparingTo("1795");
        assertThat(r.personalRelief()).isEqualByComparingTo("1795");
        assertThat(r.paye()).isZero();
        assertThat(r.netPay()).isEqualByComparingTo("17950");
        assertThat(salary("10000", Y4).shif()).isEqualByComparingTo("300");
    }

    @Test
    void nssfLimitsFollowTheRatesInForce() {
        var r = salary("80000", rates("8000", "72000"));
        assertThat(r.nssfTier1()).isEqualByComparingTo("480");
        assertThat(r.nssfTier2()).isEqualByComparingTo("3840");
    }

    @Test
    void topBand() {
        var r = salary("1000000", Y4);
        assertThat(r.nssf()).isEqualByComparingTo("6480");
        assertThat(r.taxablePay()).isEqualByComparingTo("951020");
        assertThat(r.taxCharged()).isEqualByComparingTo("295140.35");
        assertThat(r.paye()).isEqualByComparingTo("292740.35");
    }

    @Test
    void nonTaxablePayAndDeductions() {
        var r = PayCalculator.compute(List.of(
                new PayCalculator.Line("EARNING", new BigDecimal("100000"), true),
                new PayCalculator.Line("EARNING", new BigDecimal("6000"), false),
                new PayCalculator.Line("DEDUCTION", new BigDecimal("4000"), true)), Y4);
        assertThat(r.grossPay()).isEqualByComparingTo("106000");
        assertThat(r.taxableGross()).isEqualByComparingTo("100000");
        assertThat(r.paye()).isEqualByComparingTo("19308.35");
        assertThat(r.otherDeductions()).isEqualByComparingTo("4000");
        assertThat(r.netPay()).isEqualByComparingTo("72441.65");
    }
}
