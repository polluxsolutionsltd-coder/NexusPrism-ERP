package ke.nexusprism.erp.service;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;

/**
 * Works out SLA deadlines. With 24/7 cover every hour counts. With business-hours cover only
 * Monday to Friday, 08:00 to 17:00 Nairobi time, outside public holidays, counts: a ticket
 * logged on Friday at 16:00 with four hours to respond is due on Monday at 11:00.
 */
final class SlaClock {

    static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");
    static final LocalTime OPEN = LocalTime.of(8, 0);
    static final LocalTime CLOSE = LocalTime.of(17, 0);

    private SlaClock() {
    }

    static boolean workingDay(LocalDate d, Set<LocalDate> holidays) {
        return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY && !holidays.contains(d);
    }

    /** The moment {@code minutes} of covered time after {@code from}. */
    static OffsetDateTime addMinutes(OffsetDateTime from, long minutes, String coverage, Set<LocalDate> holidays) {
        if ("ALWAYS".equals(coverage)) {
            return from.plusMinutes(minutes);
        }
        ZonedDateTime t = from.atZoneSameInstant(NAIROBI);
        long left = minutes;
        for (int guard = 0; guard < 5000; guard++) {
            LocalDate d = t.toLocalDate();
            if (!workingDay(d, holidays) || !t.toLocalTime().isBefore(CLOSE)) {
                t = d.plusDays(1).atTime(OPEN).atZone(NAIROBI);
                continue;
            }
            if (t.toLocalTime().isBefore(OPEN)) {
                t = d.atTime(OPEN).atZone(NAIROBI);
            }
            long today = Duration.between(t.toLocalTime(), CLOSE).toMinutes();
            if (left <= today) {
                return t.plusMinutes(left).toOffsetDateTime();
            }
            left -= today;
            t = d.plusDays(1).atTime(OPEN).atZone(NAIROBI);
        }
        throw new IllegalStateException("SLA deadline too far ahead");
    }

    static OffsetDateTime addHours(OffsetDateTime from, int hours, String coverage, Set<LocalDate> holidays) {
        return addMinutes(from, hours * 60L, coverage, holidays);
    }

    /** Covered minutes between two moments (zero if {@code to} is not after {@code from}). */
    static long minutesBetween(OffsetDateTime from, OffsetDateTime to, String coverage, Set<LocalDate> holidays) {
        if (!to.isAfter(from)) {
            return 0;
        }
        if ("ALWAYS".equals(coverage)) {
            return Duration.between(from, to).toMinutes();
        }
        ZonedDateTime a = from.atZoneSameInstant(NAIROBI);
        ZonedDateTime b = to.atZoneSameInstant(NAIROBI);
        long total = 0;
        for (LocalDate d = a.toLocalDate(); !d.isAfter(b.toLocalDate()); d = d.plusDays(1)) {
            if (!workingDay(d, holidays)) {
                continue;
            }
            ZonedDateTime open = d.atTime(OPEN).atZone(NAIROBI);
            ZonedDateTime close = d.atTime(CLOSE).atZone(NAIROBI);
            ZonedDateTime s = a.isAfter(open) ? a : open;
            ZonedDateTime e = b.isBefore(close) ? b : close;
            if (e.isAfter(s)) {
                total += Duration.between(s, e).toMinutes();
            }
        }
        return total;
    }
}
