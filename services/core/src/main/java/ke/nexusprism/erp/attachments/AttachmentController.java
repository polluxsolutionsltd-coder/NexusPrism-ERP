package ke.nexusprism.erp.attachments;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.projects.ProjectController;
import ke.nexusprism.erp.projects.TenderController;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.security.Permissions;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Files prepared elsewhere, such as an architecture design, a proposal or a scoping
 * document, kept on a project, tender, customer, supplier or ERP document. On a project or
 * tender a file can belong to a stage.
 *
 * <p>Files are stored in the database, so they survive restarts and redeploys of hosts whose
 * disk is temporary, and are backed up with the rest of the data.
 */
@RestController
@RequestMapping("/api/v1/attachments")
public class AttachmentController {

    /** Largest file accepted. */
    public static final int MAX_BYTES = 25 * 1024 * 1024;

    public static final List<String> CATEGORIES = List.of(
            // Project work
            "DESIGN", "PROPOSAL", "SCOPING", "SPECIFICATION", "DRAWING", "REPORT", "CERTIFICATE", "PHOTO",
            // Award, contract and guarantees
            "AWARD_LETTER", "AWARD_ACCEPTANCE", "CONTRACT", "CUSTOMER_LPO", "PERFORMANCE_GUARANTEE", "BID_SECURITY",
            "ADVANCE_PAYMENT_GUARANTEE", "INSURANCE", "COMPLETION_CERTIFICATE",
            // Know your customer (KYC)
            "KYC_INCORPORATION", "KYC_CR12", "KYC_KRA_PIN", "KYC_TAX_COMPLIANCE", "KYC_DIRECTOR_ID", "KYC_BANK",
            "KYC_OTHER",
            "CORRESPONDENCE", "OTHER");

    /** Types a browser may show in a tab; anything else is only ever downloaded. */
    private static final Set<String> VIEWABLE = Set.of("application/pdf", "image/png", "image/jpeg", "image/gif",
            "image/webp", "text/plain");

    /** The records files can be kept on: their table, whether they belong to a company, and who may see them. */
    enum RecordType {
        PROJECT("projects", true, Permissions.PROJECTS_READ, Permissions.PROJECTS_MANAGE, ProjectController.STAGES),
        TENDER("tenders", true, Permissions.PROJECTS_READ, Permissions.PROJECTS_MANAGE, TenderController.STAGES),
        CUSTOMER("customers", false, Permissions.SALES_READ, Permissions.SALES_MANAGE, List.of()),
        SUPPLIER("suppliers", false, Permissions.PURCHASING_READ, Permissions.PURCHASING_MANAGE, List.of()),
        QUOTATION("quotations", true, Permissions.SALES_READ, Permissions.SALES_MANAGE, List.of()),
        INVOICE("sales_invoices", true, Permissions.SALES_READ, Permissions.SALES_MANAGE, List.of()),
        PURCHASE_ORDER("purchase_orders", true, Permissions.PURCHASING_READ, Permissions.PURCHASING_MANAGE, List.of()),
        BILL("supplier_bills", true, Permissions.PURCHASING_READ, Permissions.PURCHASING_MANAGE, List.of()),
        EMPLOYEE("staff", true, Permissions.HR_READ, Permissions.HR_MANAGE, List.of()),
        ASSET("service_assets", true, Permissions.SERVICE_READ, Permissions.SERVICE_MANAGE, List.of()),
        SERVICE_CONTRACT("service_contracts", true, Permissions.SERVICE_READ, Permissions.SERVICE_MANAGE, List.of()),
        TICKET("service_tickets", true, Permissions.SERVICE_READ, Permissions.SERVICE_MANAGE, List.of()),
        MAINTENANCE_VISIT("maintenance_visits", true, Permissions.SERVICE_READ, Permissions.SERVICE_MANAGE, List.of()),
        SERVICE_RETURN("service_returns", true, Permissions.SERVICE_READ, Permissions.SERVICE_MANAGE, List.of()),
        PRODUCT("products", true, Permissions.ENGINEERING_READ, Permissions.ENGINEERING_MANAGE, List.of()),
        ENGINEERING_CHANGE("engineering_changes", true, Permissions.ENGINEERING_READ, Permissions.ENGINEERING_MANAGE,
                List.of()),
        FIRMWARE_RELEASE("firmware_releases", true, Permissions.ENGINEERING_READ, Permissions.ENGINEERING_MANAGE,
                List.of());

        final String table;
        final boolean perCompany;
        final String read;
        final String manage;
        final List<String> stages;

        RecordType(String table, boolean perCompany, String read, String manage, List<String> stages) {
            this.table = table;
            this.perCompany = perCompany;
            this.read = read;
            this.manage = manage;
            this.stages = stages;
        }

        static RecordType of(String s) {
            try {
                return valueOf(s == null ? "" : s.trim().toUpperCase().replace('-', '_'));
            } catch (IllegalArgumentException e) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Files cannot be attached to " + s);
            }
        }
    }

    private final JdbcClient jdbc;
    private final AuditService audit;

    public AttachmentController(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    private static final String SELECT_SQL = """
            SELECT a.id, a.record_type, a.record_id, a.stage, a.category, a.title, a.file_name, a.content_type,
                   a.size_bytes, a.notes, u.full_name AS uploaded_by_name, a.created_at
            FROM attachments a LEFT JOIN users u ON u.id = a.uploaded_by
            """;

    /** The files on a record, newest first. */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public List<Attachment> list(@RequestParam String recordType, @RequestParam UUID recordId) {
        RecordType type = RecordType.of(recordType);
        require(type.read);
        return jdbc.sql(SELECT_SQL + " WHERE a.record_type = :type AND a.record_id = :id ORDER BY a.created_at DESC")
                .param("type", type.name())
                .param("id", recordId)
                .query(Attachment.class)
                .list();
    }

    /**
     * Adds a file. The body is the file itself; its name, title, category and stage come in
     * the query string, so the browser can send any file as it is.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public Attachment upload(@RequestParam String recordType, @RequestParam UUID recordId,
            @RequestParam String fileName, @RequestParam(required = false) String title,
            @RequestParam(required = false) String category, @RequestParam(required = false) String stage,
            @RequestParam(required = false) String notes, @RequestParam(required = false) String contentType,
            InputStream body) throws IOException {
        RecordType type = RecordType.of(recordType);
        if (!fieldJob(type, recordId)) {
            require(type.manage);
        }
        UUID entityId = recordCompany(type, recordId);
        String name = cleanFileName(fileName);
        String cat = category(category);
        String st = stage(type, stage);
        String cleanTitle = blankToNull(title) != null ? title.trim() : stripExtension(name);
        String cleanNotes = blankToNull(notes);
        if (cleanTitle.length() > 200) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Keep the title under 200 characters");
        }
        if (cleanNotes != null && cleanNotes.length() > 2000) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Keep the notes under 2,000 characters");
        }
        byte[] data = body.readNBytes(MAX_BYTES + 1);
        if (data.length == 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The file is empty");
        }
        if (data.length > MAX_BYTES) {
            throw new ApiException(HttpStatus.CONTENT_TOO_LARGE,
                    "Files can be up to " + (MAX_BYTES / 1024 / 1024) + " MB. Compress the file or split it into parts.");
        }
        // A file sent again (the field app retrying after a dropped connection) is kept once.
        String sha = sha256(data);
        var existing = jdbc.sql("""
                SELECT id FROM attachments WHERE record_type = :type AND record_id = :record AND sha256 = :sha
                  AND file_name = :fileName
                """)
                .param("type", type.name())
                .param("record", recordId)
                .param("sha", sha)
                .param("fileName", name)
                .query(UUID.class)
                .optional();
        if (existing.isPresent()) {
            return find(existing.get());
        }
        UUID id = UUID.randomUUID();
        UUID tenant = TenantContext.require();
        jdbc.sql("""
                INSERT INTO attachments (id, tenant_id, legal_entity_id, record_type, record_id, stage, category, title,
                    file_name, content_type, size_bytes, sha256, notes, uploaded_by)
                VALUES (:id, :tenant, :entity, :type, :record, :stage, :category, :title, :fileName, :contentType,
                    :size, :sha, :notes, :user)
                """)
                .param("id", id)
                .param("tenant", tenant)
                .param("entity", entityId)
                .param("type", type.name())
                .param("record", recordId)
                .param("stage", st)
                .param("category", cat)
                .param("title", cleanTitle)
                .param("fileName", name)
                .param("contentType", contentType(name, contentType))
                .param("size", (long) data.length)
                .param("sha", sha)
                .param("notes", cleanNotes)
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
        jdbc.sql("INSERT INTO attachment_files (attachment_id, tenant_id, data) VALUES (:id, :tenant, :data)")
                .param("id", id)
                .param("tenant", tenant)
                .param("data", data)
                .update();
        audit.record(AuthenticatedUser.userId(), "ATTACHMENT_ADDED", type.name().toLowerCase(), recordId,
                Map.of("attachmentId", id, "fileName", name, "category", cat, "bytes", data.length));
        return find(id);
    }

    /** The file itself: shown in the browser when it can be, otherwise downloaded. */
    @GetMapping("/{id}/file")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> file(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean download) {
        Attachment a = find(id);
        require(RecordType.of(a.recordType()).read);
        byte[] data = jdbc.sql("SELECT data FROM attachment_files WHERE attachment_id = :id")
                .param("id", id)
                .query(byte[].class)
                .single();
        boolean viewable = VIEWABLE.contains(a.contentType());
        var disposition = (viewable && !download ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(a.fileName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .contentType(viewable ? MediaType.parseMediaType(a.contentType()) : MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                // Never let an uploaded file run as part of the app.
                .header("Content-Security-Policy", "sandbox; default-src 'none'; img-src 'self' data:; style-src 'unsafe-inline'")
                .cacheControl(CacheControl.noStore())
                .body(data);
    }

    /** Changes the title, category, stage or notes; the file stays the same. */
    @PutMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public Attachment update(@PathVariable UUID id, @Valid @RequestBody Change r) {
        Attachment a = find(id);
        RecordType type = RecordType.of(a.recordType());
        require(type.manage);
        jdbc.sql("UPDATE attachments SET title = :title, category = :category, stage = :stage, notes = :notes WHERE id = :id")
                .param("title", r.title().trim())
                .param("category", category(r.category()))
                .param("stage", stage(type, r.stage()))
                .param("notes", blankToNull(r.notes()))
                .param("id", id)
                .update();
        audit.record(AuthenticatedUser.userId(), "ATTACHMENT_UPDATED", type.name().toLowerCase(), a.recordId(),
                Map.of("attachmentId", id, "fileName", a.fileName()));
        return find(id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public void delete(@PathVariable UUID id) {
        Attachment a = find(id);
        RecordType type = RecordType.of(a.recordType());
        require(type.manage);
        jdbc.sql("DELETE FROM attachments WHERE id = :id").param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "ATTACHMENT_REMOVED", type.name().toLowerCase(), a.recordId(),
                Map.of("attachmentId", id, "fileName", a.fileName(), "title", a.title()));
    }

    // ---- helpers ---------------------------------------------------------------------------

    private Attachment find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE a.id = :id")
                .param("id", id)
                .query(Attachment.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "File not found"));
    }

    /** Checks the record exists and returns its company (null for customers and suppliers). */
    private UUID recordCompany(RecordType type, UUID recordId) {
        String column = type.perCompany ? "legal_entity_id" : "CAST(NULL AS uuid)";
        var row = jdbc.sql("SELECT " + column + " AS entity FROM " + type.table + " WHERE id = :id")
                .param("id", recordId)
                .query((rs, n) -> new Object[] {rs.getObject("entity", UUID.class)})
                .optional();
        if (row.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND,
                    type.name().charAt(0) + type.name().substring(1).toLowerCase().replace('_', ' ') + " not found");
        }
        return (UUID) row.get()[0];
    }

    private static String stage(RecordType type, String stage) {
        String s = blankToNull(stage);
        if (s == null) {
            return null;
        }
        if (!type.stages.contains(s)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, type.stages.isEmpty()
                    ? "Only files on projects and tenders have a stage"
                    : "Unknown stage " + s);
        }
        return s;
    }

    private static String category(String category) {
        String c = blankToNull(category);
        if (c == null) {
            return "OTHER";
        }
        if (!CATEGORIES.contains(c)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Unknown kind of file " + c);
        }
        return c;
    }

    /** Keeps only the name itself: no folders, no control characters. */
    static String cleanFileName(String fileName) {
        String name = fileName == null ? "" : fileName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("\\p{Cntrl}", "").trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Give the file a name");
        }
        return name.length() > 200 ? name.substring(name.length() - 200) : name;
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** The type known for the file's extension, else what the browser said, else plain bytes. */
    private static String contentType(String fileName, String given) {
        var byName = MediaTypeFactory.getMediaType(fileName);
        if (byName.isPresent()) {
            return byName.get().getType() + "/" + byName.get().getSubtype();
        }
        if (given != null && given.matches("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+")) {
            return given.toLowerCase();
        }
        return MediaType.APPLICATION_OCTET_STREAM_VALUE;
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Technicians with field access may add photos and job cards to the tickets and
     * maintenance visits assigned to them, without wider service rights.
     */
    private boolean fieldJob(RecordType type, UUID recordId) {
        if (type != RecordType.TICKET && type != RecordType.MAINTENANCE_VISIT) {
            return false;
        }
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getAuthorities().stream().noneMatch(a -> Permissions.SERVICE_FIELD.equals(a.getAuthority()))) {
            return false;
        }
        return jdbc.sql("SELECT count(*) FROM " + type.table + " r JOIN staff s ON s.id = r.assigned_to"
                        + " WHERE r.id = :id AND s.user_id = :user")
                .param("id", recordId)
                .param("user", AuthenticatedUser.userId())
                .query(Integer.class)
                .single() > 0;
    }

    private static void require(String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getAuthorities().stream().noneMatch(a -> permission.equals(a.getAuthority()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You do not have permission for these files");
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // ---- records ---------------------------------------------------------------------------

    public record Attachment(UUID id, String recordType, UUID recordId, String stage, String category, String title,
            String fileName, String contentType, long sizeBytes, String notes, String uploadedByName,
            OffsetDateTime createdAt) {
    }

    public record Change(@NotBlank @Size(max = 200) String title, String category, String stage,
            @Size(max = 2000) String notes) {
    }
}
