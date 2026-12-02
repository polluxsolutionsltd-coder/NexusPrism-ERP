package ke.nexusprism.erp.web;

import java.sql.SQLException;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps domain and database errors to RFC 9457 problem responses. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final String CHECK_VIOLATION = "23514";
    private static final String FOREIGN_KEY_VIOLATION = "23503";

    @ExceptionHandler(ApiException.class)
    ProblemDetail handle(ApiException e) {
        return ProblemDetail.forStatusAndDetail(e.status(), e.getMessage());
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
