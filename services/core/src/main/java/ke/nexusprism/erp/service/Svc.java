package ke.nexusprism.erp.service;

import java.util.UUID;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Small helpers shared by the after-sales controllers. */
final class Svc {

    private Svc() {
    }

    static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }

    static ApiException notFound(String what) {
        return new ApiException(HttpStatus.NOT_FOUND, what + " not found");
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** Fails unless the customer exists and is active. */
    static void requireCustomer(JdbcClient jdbc, UUID customerId) {
        Boolean active = jdbc.sql("SELECT is_active FROM customers WHERE id = :id").param("id", customerId)
                .query(Boolean.class).optional().orElseThrow(() -> unprocessable("Choose a customer"));
        if (!active) {
            throw unprocessable("That customer is inactive");
        }
    }
}
