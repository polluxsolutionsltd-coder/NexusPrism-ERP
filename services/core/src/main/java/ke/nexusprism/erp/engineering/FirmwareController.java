package ke.nexusprism.erp.engineering;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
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
 * Firmware releases of firmware products, tied to the Git tag and commit they were built
 * from and the checksum of the image. A release is drafted, then released by someone who
 * approves engineering changes; a bad release is withdrawn with a reason, and the BOMs that
 * pin it are listed so they can be changed.
 */
@RestController
@RequestMapping("/api/v1/engineering/firmware")
public class FirmwareController {

    private final JdbcClient jdbc;
    private final ProductController products;
    private final AuditService audit;

    public FirmwareController(JdbcClient jdbc, ProductController products, AuditService audit) {
        this.jdbc = jdbc;
        this.products = products;
        this.audit = audit;
    }

    public record Release(UUID id, UUID legalEntityId, UUID productId, String productCode, String productName,
            String version, String gitTag, String gitCommit, String checksum, String releaseNotes, String status,
            OffsetDateTime releasedAt, String releasedByName, String withdrawnReason, int usedInBoms,
            OffsetDateTime createdAt) {
    }

    public record ReleaseRequest(@NotNull UUID productId, @NotBlank String version, String gitTag, String gitCommit,
            String checksum, String releaseNotes) {
    }

    public record UpdateRequest(String gitTag, String gitCommit, String checksum, String releaseNotes) {
    }

    public record Withdraw(@NotBlank String reason) {
    }

    public record PinnedIn(UUID productId, String code, String name, UUID revisionId, String revision, String status) {
    }

    public record ReleaseDetail(Release release, List<PinnedIn> pinnedIn) {
    }

    static final String SELECT_SQL = """
            SELECT f.id, f.legal_entity_id, f.product_id, p.code AS product_code, p.name AS product_name, f.version,
                   f.git_tag, f.git_commit, f.checksum, f.release_notes, f.status, f.released_at,
                   u.full_name AS released_by_name, f.withdrawn_reason,
                   (SELECT count(DISTINCT l.revision_id) FROM bom_lines l JOIN bom_revisions r ON r.id = l.revision_id
                      WHERE l.firmware_release_id = f.id AND r.status IN ('RELEASED', 'DRAFT')) AS used_in_boms,
                   f.created_at
            FROM firmware_releases f
            JOIN products p ON p.id = f.product_id
            LEFT JOIN users u ON u.id = f.released_by
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('engineering.read')")
    @Transactional(readOnly = true)
    public List<Release> list(@RequestParam UUID entityId, @RequestParam(required = false) UUID productId) {
        return jdbc.sql(SELECT_SQL + """
                 WHERE f.legal_entity_id = :entity AND (CAST(:product AS uuid) IS NULL OR f.product_id = :product)
                 ORDER BY f.created_at DESC
                """).param("entity", entityId).param("product", productId).query(Release.class).list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('engineering.read')")
    @Transactional(readOnly = true)
    public ReleaseDetail get(@PathVariable UUID id) {
        Release f = find(id);
        List<PinnedIn> pinned = jdbc.sql("""
                SELECT DISTINCT p.id AS product_id, p.code, p.name, r.id AS revision_id, r.revision, r.status
                FROM bom_lines l JOIN bom_revisions r ON r.id = l.revision_id JOIN products p ON p.id = r.product_id
                WHERE l.firmware_release_id = :id AND r.status IN ('RELEASED', 'DRAFT')
                ORDER BY p.code, r.revision
                """).param("id", id).query(PinnedIn.class).list();
        return new ReleaseDetail(f, pinned);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public ReleaseDetail create(@Valid @RequestBody ReleaseRequest r) {
        ProductController.Product p = products.find(r.productId());
        if (!"FIRMWARE".equals(p.kind())) {
            throw Eng.unprocessable(p.code() + " is not a firmware product");
        }
        String version = r.version().trim();
        if (!version.matches("^[0-9A-Za-z][0-9A-Za-z.+_-]{0,39}$")) {
            throw Eng.unprocessable("Use a version such as 2.4.1 or 2.4.1-rc1");
        }
        UUID id;
        try {
            id = jdbc.sql("""
                    INSERT INTO firmware_releases (tenant_id, legal_entity_id, product_id, version, created_by)
                    VALUES (:tenant, :entity, :product, :version, :user) RETURNING id
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", p.legalEntityId())
                    .param("product", p.id())
                    .param("version", version)
                    .param("user", AuthenticatedUser.userIdOrNull())
                    .query(UUID.class)
                    .single();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, p.code() + " already has a version " + version);
        }
        write(id, new UpdateRequest(r.gitTag(), r.gitCommit(), r.checksum(), r.releaseNotes()));
        return get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public ReleaseDetail update(@PathVariable UUID id, @RequestBody UpdateRequest r) {
        Release f = find(id);
        if (!"DRAFT".equals(f.status())) {
            throw Eng.unprocessable(f.productCode() + " " + f.version() + " is " + f.status().toLowerCase()
                    + "; release a new version instead");
        }
        write(id, r);
        return get(id);
    }

    private void write(UUID id, UpdateRequest r) {
        String commit = Eng.blankToNull(r.gitCommit());
        String checksum = Eng.blankToNull(r.checksum());
        if (commit != null && !commit.toLowerCase().matches("^[0-9a-f]{7,40}$")) {
            throw Eng.unprocessable("A Git commit is 7 to 40 hexadecimal characters");
        }
        if (checksum != null && !checksum.toLowerCase().matches("^[0-9a-f]{64}$")) {
            throw Eng.unprocessable("The checksum is the image's SHA-256: 64 hexadecimal characters");
        }
        jdbc.sql("""
                UPDATE firmware_releases SET git_tag = :tag, git_commit = :commit, checksum = :checksum,
                       release_notes = :notes
                WHERE id = :id
                """)
                .param("id", id)
                .param("tag", Eng.blankToNull(r.gitTag()))
                .param("commit", commit == null ? null : commit.toLowerCase())
                .param("checksum", checksum == null ? null : checksum.toLowerCase())
                .param("notes", Eng.blankToNull(r.releaseNotes()))
                .update();
    }

    @PostMapping("/{id}/release")
    @PreAuthorize("hasAuthority('engineering.approve')")
    @Transactional
    public ReleaseDetail release(@PathVariable UUID id) {
        Release f = lock(id);
        if (!"DRAFT".equals(f.status())) {
            throw Eng.unprocessable(f.version() + " is already " + f.status().toLowerCase());
        }
        if (f.gitCommit() == null || f.checksum() == null) {
            throw Eng.unprocessable("Give the Git commit and the image checksum before releasing, so every unit's"
                    + " firmware can be traced to its source");
        }
        jdbc.sql("UPDATE firmware_releases SET status = 'RELEASED', released_at = now(), released_by = :user WHERE id = :id")
                .param("user", AuthenticatedUser.userIdOrNull()).param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "FIRMWARE_RELEASED", "firmware_release", id,
                Map.of("product", f.productCode(), "version", f.version()));
        return get(id);
    }

    @PostMapping("/{id}/withdraw")
    @PreAuthorize("hasAuthority('engineering.approve')")
    @Transactional
    public ReleaseDetail withdraw(@PathVariable UUID id, @Valid @RequestBody Withdraw r) {
        Release f = lock(id);
        if (!"RELEASED".equals(f.status())) {
            throw Eng.unprocessable("Only a released version can be withdrawn");
        }
        jdbc.sql("UPDATE firmware_releases SET status = 'WITHDRAWN', withdrawn_reason = :reason WHERE id = :id")
                .param("reason", r.reason().trim()).param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "FIRMWARE_WITHDRAWN", "firmware_release", id,
                Map.of("product", f.productCode(), "version", f.version(), "reason", r.reason().trim()));
        return get(id);
    }

    Release find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE f.id = :id").param("id", id).query(Release.class).optional()
                .orElseThrow(() -> Eng.notFound("Firmware release"));
    }

    private Release lock(UUID id) {
        jdbc.sql("SELECT id FROM firmware_releases WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class)
                .optional().orElseThrow(() -> Eng.notFound("Firmware release"));
        return find(id);
    }
}
