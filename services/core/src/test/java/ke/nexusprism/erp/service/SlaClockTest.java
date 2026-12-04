package ke.nexusprism.erp.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SlaClockTest {

    private static OffsetDateTime eat(String s) {
        return OffsetDateTime.parse(s + "+03:00");
    }

    @Test
    void businessHoursSkipNightsWeekendsAndHolidays() {
        // Friday 16:00 plus 4 hours: one hour on Friday, three on Monday.
        assertThat(SlaClock.addHours(eat("2026-12-04T16:00:00"), 4, "BUSINESS", Set.of()))
                .isEqualTo(eat("2026-12-07T11:00:00"));
        // Logged at 06:30: the clock starts at 08:00.
        assertThat(SlaClock.addHours(eat("2026-12-07T06:30:00"), 2, "BUSINESS", Set.of()))
                .isEqualTo(eat("2026-12-07T10:00:00"));
        // A full working day of 9 hours ends at 17:00, not the next morning.
        assertThat(SlaClock.addHours(eat("2026-12-07T08:00:00"), 9, "BUSINESS", Set.of()))
                .isEqualTo(eat("2026-12-07T17:00:00"));
        // Friday 25 December and Monday 28 December... only the 25th is a holiday here.
        assertThat(SlaClock.addHours(eat("2026-12-24T16:00:00"), 2, "BUSINESS", Set.of(LocalDate.of(2026, 12, 25))))
                .isEqualTo(eat("2026-12-28T09:00:00"));
    }

    @Test
    void alwaysCountsEveryHour() {
        assertThat(SlaClock.addHours(eat("2026-12-04T16:00:00"), 24, "ALWAYS", Set.of()))
                .isEqualTo(eat("2026-12-05T16:00:00"));
        assertThat(SlaClock.minutesBetween(eat("2026-12-04T16:00:00"), eat("2026-12-05T16:30:00"), "ALWAYS", Set.of()))
                .isEqualTo(24 * 60 + 30);
    }

    @Test
    void coveredMinutesBetweenTwoMoments() {
        // Friday 16:00 to Monday 09:30 is 60 + 90 covered minutes.
        assertThat(SlaClock.minutesBetween(eat("2026-12-04T16:00:00"), eat("2026-12-07T09:30:00"), "BUSINESS", Set.of()))
                .isEqualTo(150);
        assertThat(SlaClock.minutesBetween(eat("2026-12-05T10:00:00"), eat("2026-12-05T12:00:00"), "BUSINESS", Set.of()))
                .isZero();
    }
}
