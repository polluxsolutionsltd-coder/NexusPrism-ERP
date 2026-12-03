package ke.nexusprism.erp.projects;

import java.util.UUID;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;

/** Small helpers shared by the project delivery controllers. */
final class Delivery {

    private Delivery() {
    }

    record ProjectRef(UUID id, UUID legalEntityId, String number, String status, UUID businessLineId) {
    }

    static ProjectRef project(JdbcClient jdbc, UUID id) {
        return jdbc.sql("SELECT id, legal_entity_id, number, status, business_line_id FROM projects WHERE id = :id")
                .param("id", id)
                .query(ProjectRef.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Project not found"));
    }

    /** A project that work can still be booked to: not completed or stopped. */
    static ProjectRef running(JdbcClient jdbc, UUID id) {
        ProjectRef p = project(jdbc, id);
        if (p.status().equals("STOPPED") || p.status().equals("COMPLETED")) {
            throw unprocessable("Project " + p.number() + " is " + p.status().toLowerCase());
        }
        return p;
    }

    static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }

    static boolean hasAuthority(String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> permission.equals(a.getAuthority()));
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
