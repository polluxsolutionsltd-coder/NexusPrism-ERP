package ke.nexusprism.erp.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

/** Billing periods of a service contract. */
final class ContractPeriods {

    private ContractPeriods() {
    }

    record Period(LocalDate start, LocalDate end, BigDecimal amount) {
    }

    static int months(String frequency) {
        return switch (frequency) {
            case "QUARTERLY" -> 3;
            case "SEMI_ANNUALLY" -> 6;
            case "ANNUALLY" -> 12;
            default -> 1;
        };
    }

    /**
     * The period after the last one invoiced (or the first), or null once the contract's end
     * date is passed. Periods run from the start date in whole months; the last one stops at the
     * end date and is charged pro rata by days.
     */
    static Period next(LocalDate start, LocalDate end, String frequency, BigDecimal fee, LocalDate lastInvoicedEnd) {
        LocalDate from = lastInvoicedEnd == null ? start : lastInvoicedEnd.plusDays(1);
        if (end != null && from.isAfter(end)) {
            return null;
        }
        // Count whole periods from the start date so month ends do not drift (31 Jan, 28 Feb, 31 Mar).
        int months = months(frequency);
        long n = 0;
        while (!start.plusMonths((n + 1) * months).isAfter(from)) {
            n++;
        }
        LocalDate periodStart = start.plusMonths(n * months);
        LocalDate fullEnd = start.plusMonths((n + 1) * months).minusDays(1);
        LocalDate to = end != null && end.isBefore(fullEnd) ? end : fullEnd;
        long days = from.datesUntil(to.plusDays(1)).count();
        long full = periodStart.datesUntil(fullEnd.plusDays(1)).count();
        BigDecimal amount = days == full ? fee
                : fee.multiply(BigDecimal.valueOf(days)).divide(BigDecimal.valueOf(full), 2, RoundingMode.HALF_UP);
        return new Period(from, to, amount);
    }
}
