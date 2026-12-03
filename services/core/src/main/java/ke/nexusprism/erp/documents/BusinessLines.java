package ke.nexusprism.erp.documents;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Checks the business line chosen for a document. */
public final class BusinessLines {

    private BusinessLines() {
    }

    /** Returns the id when it names an active business line of the tenant; null stays null. */
    public static UUID requireActive(JdbcClient jdbc, UUID id) {
        if (id == null) {
            return null;
        }
        var row = jdbc.sql("SELECT name, is_active FROM business_lines WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getBoolean(2)})
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Business line not found"));
        if (!(Boolean) row[1]) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Business line " + row[0] + " is inactive");
        }
        return id;
    }

    /** The one business line all the given ones share, or null when they differ or are missing. */
    public static UUID common(Collection<UUID> ids) {
        List<UUID> distinct = ids.stream().distinct().toList();
        return distinct.size() == 1 && distinct.get(0) != null ? distinct.get(0) : null;
    }
}
