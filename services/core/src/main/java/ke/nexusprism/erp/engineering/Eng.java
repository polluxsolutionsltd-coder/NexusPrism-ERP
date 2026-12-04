package ke.nexusprism.erp.engineering;

import java.util.Set;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;

/** Small helpers shared by the engineering controllers. */
final class Eng {

    static final Set<String> KINDS = Set.of("HARDWARE", "FIRMWARE", "SOFTWARE", "SYSTEM");
    static final Set<String> LIFECYCLES = Set.of("DESIGN", "ACTIVE", "OBSOLETE");

    private Eng() {
    }

    static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }

    static ApiException notFound(String what) {
        return new ApiException(HttpStatus.NOT_FOUND, what + " not found");
    }

    static ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, message);
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    static boolean has(String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> permission.equals(a.getAuthority()));
    }

    /** The revision after this one: A to B, Z to AA, 1 to 2, 1.0 to 1.1. */
    static String nextRevision(String current) {
        if (current == null) {
            return "A";
        }
        if (current.matches("[0-9]+")) {
            return String.valueOf(Long.parseLong(current) + 1);
        }
        if (current.matches("[0-9]+\\.[0-9]+")) {
            String[] p = current.split("\\.");
            return p[0] + "." + (Integer.parseInt(p[1]) + 1);
        }
        if (current.matches("[A-Z]+")) {
            char[] c = current.toCharArray();
            int i = c.length - 1;
            while (i >= 0 && c[i] == 'Z') {
                c[i] = 'A';
                i--;
            }
            if (i < 0) {
                return "A" + new String(c);
            }
            c[i]++;
            return new String(c);
        }
        return current + "-1";
    }
}
