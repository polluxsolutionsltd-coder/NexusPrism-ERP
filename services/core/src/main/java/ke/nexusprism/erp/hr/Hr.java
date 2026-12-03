package ke.nexusprism.erp.hr;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.MonthDay;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;

/** Small helpers shared by the HR controllers. */
final class Hr {

    private Hr() {
    }

    static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }

    static ApiException notFound(String what) {
        return new ApiException(HttpStatus.NOT_FOUND, what + " not found");
    }

    static boolean has(String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> permission.equals(a.getAuthority()));
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** The employee record of the signed-in user in a company, if they have one. */
    static UUID ownStaffId(JdbcClient jdbc, UUID entityId) {
        return jdbc.sql("SELECT id FROM staff WHERE legal_entity_id = :entity AND user_id = :user")
                .param("entity", entityId)
                .param("user", AuthenticatedUser.userId())
                .query(UUID.class)
                .optional()
                .orElse(null);
    }

    /**
     * Days of leave between two dates inclusive. Working days leave out Saturdays, Sundays and
     * the given public holidays; calendar days count every day.
     */
    static int countDays(LocalDate start, LocalDate end, boolean workingDays, Set<LocalDate> holidays) {
        int days = 0;
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            if (!workingDays) {
                days++;
            } else if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY
                    && !holidays.contains(d)) {
                days++;
            }
        }
        return days;
    }

    /** Easter Sunday in the Gregorian calendar (anonymous Gregorian algorithm). */
    static LocalDate easter(int year) {
        int a = year % 19;
        int b = year / 100;
        int c = year % 100;
        int d = b / 4;
        int e = b % 4;
        int f = (b + 8) / 25;
        int g = (b - f + 1) / 3;
        int h = (19 * a + b - d - g + 15) % 30;
        int i = c / 4;
        int k = c % 4;
        int l = (32 + 2 * e + 2 * i - h - k) % 7;
        int m = (a + 11 * h + 22 * l) / 451;
        int month = (h + l - 7 * m + 114) / 31;
        int day = ((h + l - 7 * m + 114) % 31) + 1;
        return LocalDate.of(year, month, day);
    }

    /**
     * Kenya's public holidays with fixed dates, plus Good Friday and Easter Monday. Eid al-Fitr
     * and other holidays that are gazetted each year are added by hand. A holiday falling on a
     * Sunday is observed on the Monday after.
     */
    static Map<LocalDate, String> kenyaHolidays(int year) {
        Map<LocalDate, String> fixed = new LinkedHashMap<>();
        Map<MonthDay, String> dates = new LinkedHashMap<>();
        dates.put(MonthDay.of(1, 1), "New Year's Day");
        dates.put(MonthDay.of(5, 1), "Labour Day");
        dates.put(MonthDay.of(6, 1), "Madaraka Day");
        dates.put(MonthDay.of(10, 10), "Mazingira Day");
        dates.put(MonthDay.of(10, 20), "Mashujaa Day");
        dates.put(MonthDay.of(12, 12), "Jamhuri Day");
        dates.put(MonthDay.of(12, 25), "Christmas Day");
        dates.put(MonthDay.of(12, 26), "Boxing Day");
        LocalDate easter = easter(year);
        Map<LocalDate, String> all = new java.util.TreeMap<>();
        dates.forEach((md, name) -> all.put(md.atYear(year), name));
        all.put(easter.minusDays(2), "Good Friday");
        all.put(easter.plusDays(1), "Easter Monday");
        for (var e : all.entrySet()) {
            LocalDate d = e.getKey();
            fixed.putIfAbsent(d, e.getValue());
            if (d.getDayOfWeek() == DayOfWeek.SUNDAY) {
                LocalDate observed = d.plusDays(1);
                while (all.containsKey(observed) || fixed.containsKey(observed)) {
                    observed = observed.plusDays(1);
                }
                fixed.put(observed, e.getValue() + " (observed)");
            }
        }
        return fixed;
    }
}
