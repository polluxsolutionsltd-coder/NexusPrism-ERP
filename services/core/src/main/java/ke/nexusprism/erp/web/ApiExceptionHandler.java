package ke.nexusprism.erp.web;

import java.sql.SQLException;
import org.postgresql.util.PSQLException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tools.jackson.core.JacksonException;

/**
 * Maps domain and database errors to RFC 9457 problem responses. Runs before Spring's own
 * problem-details handler so unreadable request bodies get a useful message.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ApiExceptionHandler {

    private static final String CHECK_VIOLATION = "23514";
    private static final String FOREIGN_KEY_VIOLATION = "23503";

    @ExceptionHandler(ApiException.class)
    ProblemDetail handle(ApiException e) {
        return ProblemDetail.forStatusAndDetail(e.status(), e.getMessage());
    }

    @ExceptionHandler(ke.nexusprism.erp.licensing.LicenceCodec.InvalidLicenceException.class)
    ProblemDetail handle(ke.nexusprism.erp.licensing.LicenceCodec.InvalidLicenceException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
    }

    /**
     * A body that cannot be read, such as letters in an amount or a malformed date, names the
     * field and the value instead of a bare "Failed to read request".
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail handle(HttpMessageNotReadableException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof JacksonException j && !j.getPath().isEmpty()) {
                var last = j.getPath().get(j.getPath().size() - 1);
                String field = last.getPropertyName() != null ? humanise(last.getPropertyName()) : "a value";
                return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                        "Could not read " + field + ". Check it is a plain number or a date.");
            }
        }
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The request could not be read");
    }

    /** contractValue → "contract value". */
    private static String humanise(String property) {
        return property.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase();
    }

    @ExceptionHandler(DuplicateKeyException.class)
    ProblemDetail handle(DuplicateKeyException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "A record with the same unique value already exists");
    }

    /**
     * Rules the database enforces (balanced journals, lock dates, references to records of
     * the same company) surface as 422 with the database's own message. Deferred checks
     * fail at commit, which Spring reports as a {@link TransactionSystemException}.
     */
    @ExceptionHandler({DataIntegrityViolationException.class, TransactionSystemException.class})
    ProblemDetail handle(RuntimeException e) {
        PSQLException pg = findPostgresError(e);
        if (pg != null && CHECK_VIOLATION.equals(pg.getSQLState())) {
            String message = pg.getServerErrorMessage() != null ? pg.getServerErrorMessage().getMessage() : pg.getMessage();
            return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, message);
        }
        if (pg != null && FOREIGN_KEY_VIOLATION.equals(pg.getSQLState())) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
                    "A referenced record does not exist or belongs to another company");
        }
        throw e;
    }

    private static PSQLException findPostgresError(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof PSQLException pg) {
                return pg;
            }
            if (t instanceof SQLException sql && sql.getNextException() instanceof PSQLException next) {
                return next;
            }
        }
        return null;
    }
}
