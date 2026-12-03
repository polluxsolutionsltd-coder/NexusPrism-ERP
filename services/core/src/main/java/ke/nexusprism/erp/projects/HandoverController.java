package ke.nexusprism.erp.projects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Digital handover: the scope delivered, snags accepted, warranty and the issued certificates,
 * signed on screen by the customer's representative. A signed handover cannot change.
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/handovers")
public class HandoverController {

    /** A drawn signature is small; anything larger is not a signature. */
    private static final int MAX_SIGNATURE_BYTES = 200_000;
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G'};

    private final JdbcClient jdbc;
    private final SequenceService sequences;
    private final AuditService audit;

    public HandoverController(JdbcClient jdbc, SequenceService sequences, AuditService audit) {
        this.jdbc = jdbc;
        this.sequences = sequences;
        this.audit = audit;
    }

    public record Header(UUID id, UUID projectId, String number, LocalDate handoverDate, String scope, String snags,
            LocalDate warrantyUntil, String recipientName, String recipientTitle, String recipientEmail, String status,
            OffsetDateTime signedAt, String witnessedByName, boolean hasSignature) {
    }

    public record CertificateRef(UUID id, String number, String kind, String title, String result) {
    }

    public record Handover(Header header, List<CertificateRef> certificates) {
    }

    public record HandoverRequest(LocalDate handoverDate, @NotBlank String scope, String snags, LocalDate warrantyUntil,
            String recipientName, String recipientTitle, String recipientEmail, List<UUID> certificateIds) {
    }

    public record SignRequest(@NotBlank String recipientName, String recipientTitle, @NotBlank String signature) {
    }

    static final String HEADER_SQL = """
            SELECT h.id, h.project_id, h.number, h.handover_date, h.scope, h.snags, h.warranty_until, h.recipient_name,
                   h.recipient_title, h.recipient_email, h.status, h.signed_at, u.full_name AS witnessed_by_name,
                   h.signature IS NOT NULL AS has_signature
            FROM project_handovers h LEFT JOIN users u ON u.id = h.witnessed_by
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public List<Header> list(@PathVariable UUID projectId) {
        Delivery.project(jdbc, projectId);
        return jdbc.sql(HEADER_SQL + " WHERE h.project_id = :id ORDER BY h.handover_date DESC, h.number DESC")
                .param("id", projectId)
                .query(Header.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public Handover get(@PathVariable UUID projectId, @PathVariable UUID id) {
        Header h = jdbc.sql(HEADER_SQL + " WHERE h.id = :id AND h.project_id = :project")
                .param("id", id)
                .param("project", projectId)
                .query(Header.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Handover not found on this project"));
        List<CertificateRef> certs = jdbc.sql("""
                SELECT c.id, c.number, c.kind, c.title, c.result
                FROM project_handover_certificates hc JOIN test_certificates c ON c.id = hc.certificate_id
                WHERE hc.handover_id = :id ORDER BY c.number
                """)
                .param("id", id)
                .query(CertificateRef.class)
                .list();
        return new Handover(h, certs);
    }

    /** The signature image, for the PDF. */
    public byte[] signature(UUID id) {
        return jdbc.sql("SELECT signature FROM project_handovers WHERE id = :id").param("id", id)
                .query(byte[].class).optional().orElse(null);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Handover create(@PathVariable UUID projectId, @Valid @RequestBody HandoverRequest r) {
        var p = Delivery.project(jdbc, projectId);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO project_handovers (id, tenant_id, legal_entity_id, project_id, number, handover_date, scope,
                    snags, warranty_until, recipient_name, recipient_title, recipient_email, created_by)
                VALUES (:id, :tenant, :entity, :project, :number, :date, :scope, :snags, :warranty, :name, :title,
                    :email, :user)
                """)
                .params(params(r))
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", p.legalEntityId())
                .param("project", projectId)
                .param("number", sequences.next(p.legalEntityId(), "HO"))
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
        attach(projectId, p.legalEntityId(), id, r.certificateIds());
        return get(projectId, id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Handover update(@PathVariable UUID projectId, @PathVariable UUID id, @Valid @RequestBody HandoverRequest r) {
        requireDraft(projectId, id);
        jdbc.sql("""
                UPDATE project_handovers SET handover_date = :date, scope = :scope, snags = :snags,
                       warranty_until = :warranty, recipient_name = :name, recipient_title = :title,
                       recipient_email = :email
                WHERE id = :id
                """)
                .params(params(r))
                .param("id", id)
                .update();
        jdbc.sql("DELETE FROM project_handover_certificates WHERE handover_id = :id").param("id", id).update();
        attach(projectId, Delivery.project(jdbc, projectId).legalEntityId(), id, r.certificateIds());
        return get(projectId, id);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public void delete(@PathVariable UUID projectId, @PathVariable UUID id) {
        requireDraft(projectId, id);
        jdbc.sql("DELETE FROM project_handovers WHERE id = :id").param("id", id).update();
    }

    /**
     * Records the customer's signature, drawn on screen and sent as a PNG data URL. The person
     * signed in is recorded as the witness. After this the handover is locked.
     */
    @PostMapping("/{id}/sign")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Handover sign(@PathVariable UUID projectId, @PathVariable UUID id, @Valid @RequestBody SignRequest r) {
        Header h = requireDraft(projectId, id);
        String data = r.signature().trim();
        int comma = data.indexOf(',');
        if (!data.startsWith("data:image/png;base64,") || comma < 0) {
            throw Delivery.unprocessable("The signature must be a PNG image");
        }
        byte[] png;
        try {
            png = Base64.getDecoder().decode(data.substring(comma + 1));
        } catch (IllegalArgumentException e) {
            throw Delivery.unprocessable("The signature could not be read");
        }
        if (png.length < 100 || png.length > MAX_SIGNATURE_BYTES
                || !java.util.Arrays.equals(java.util.Arrays.copyOf(png, 4), PNG)) {
            throw Delivery.unprocessable("The signature could not be read");
        }
        jdbc.sql("""
                UPDATE project_handovers SET status = 'SIGNED', signature = :png, signed_at = now(),
                       recipient_name = :name, recipient_title = coalesce(:title, recipient_title), witnessed_by = :user
                WHERE id = :id
                """)
                .param("png", png)
                .param("name", r.recipientName().trim())
                .param("title", Delivery.blankToNull(r.recipientTitle()))
                .param("user", AuthenticatedUser.userIdOrNull())
                .param("id", id)
                .update();
        var p = Delivery.project(jdbc, projectId);
        jdbc.sql("""
                INSERT INTO project_events (tenant_id, legal_entity_id, project_id, kind, note, created_by)
                VALUES (:tenant, :entity, :project, 'NOTE', :note, :user)
                """)
                .param("tenant", TenantContext.require())
                .param("entity", p.legalEntityId())
                .param("project", projectId)
                .param("note", "Handover " + h.number() + " signed by " + r.recipientName().trim()
                        + (Delivery.blankToNull(r.recipientTitle()) == null ? "" : ", " + r.recipientTitle().trim()))
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
        audit.record(AuthenticatedUser.userId(), "HANDOVER_SIGNED", "project_handover", id,
                Map.of("number", h.number(), "signedBy", r.recipientName().trim()));
        return get(projectId, id);
    }

    private void attach(UUID projectId, UUID entityId, UUID handoverId, List<UUID> certificateIds) {
        for (UUID c : certificateIds == null ? List.<UUID>of() : certificateIds.stream().distinct().toList()) {
            String status = jdbc.sql("SELECT status FROM test_certificates WHERE id = :id AND project_id = :project")
                    .param("id", c).param("project", projectId).query(String.class).optional()
                    .orElseThrow(() -> Delivery.unprocessable("That certificate is not on this project"));
            if (!status.equals("ISSUED")) {
                throw Delivery.unprocessable("Only issued certificates can go into a handover");
            }
            jdbc.sql("""
                    INSERT INTO project_handover_certificates (handover_id, certificate_id, tenant_id, legal_entity_id)
                    VALUES (:h, :c, :tenant, :entity)
                    """)
                    .param("h", handoverId)
                    .param("c", c)
                    .param("tenant", TenantContext.require())
                    .param("entity", entityId)
                    .update();
        }
    }

    private Header requireDraft(UUID projectId, UUID id) {
        Header h = get(projectId, id).header();
        if (!h.status().equals("DRAFT")) {
            throw Delivery.unprocessable(h.number() + " has been signed and cannot change");
        }
        return h;
    }

    private static Map<String, Object> params(HandoverRequest r) {
        var m = new java.util.HashMap<String, Object>();
        m.put("date", r.handoverDate() == null ? LocalDate.now() : r.handoverDate());
        m.put("scope", r.scope().trim());
        m.put("snags", Delivery.blankToNull(r.snags()));
        m.put("warranty", r.warrantyUntil());
        m.put("name", Delivery.blankToNull(r.recipientName()));
        m.put("title", Delivery.blankToNull(r.recipientTitle()));
        m.put("email", Delivery.blankToNull(r.recipientEmail()));
        return m;
    }
}
