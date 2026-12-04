package ke.nexusprism.erp.engineering;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Products and their bills of materials by revision. A new product starts with an empty
 * draft revision A. The first revision can be released directly by someone who approves
 * engineering changes; after that, changes are drafted on a new revision and released
 * through an engineering change order.
 */
@RestController
@RequestMapping("/api/v1/engineering/products")
public class ProductController {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final Boms boms;
    private final AuditService audit;

    public ProductController(JdbcClient jdbc, LegalEntityRepository entities, Boms boms, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.boms = boms;
        this.audit = audit;
    }

    public record Product(UUID id, UUID legalEntityId, String code, String name, String description, String kind,
            String lifecycle, UUID itemId, String itemCode, String repositoryUrl, UUID businessLineId,
            String businessLineName, UUID releasedRevisionId, String releasedRevision, int draftRevisions,
            int openChanges, int installedUnits, OffsetDateTime createdAt) {
    }

    public record Revision(UUID id, UUID productId, String revision, String status, String notes,
            OffsetDateTime releasedAt, String releasedByName, UUID ecoId, String ecoNumber, int lineCount,
            OffsetDateTime createdAt) {
    }

    public record WhereUsed(UUID productId, String code, String name, UUID revisionId, String revision,
            String status, BigDecimal quantity) {
    }

    public record ChangeSummary(UUID id, String number, String title, String status, OffsetDateTime createdAt) {
    }

    public record ProductDetail(Product product, List<Revision> revisions, List<WhereUsed> whereUsed,
            List<ChangeSummary> changes, List<FirmwareController.Release> firmware) {
    }

    public record RevisionDetail(Revision revision, Product product, List<Boms.Line> lines, BigDecimal unitCost,
            boolean costComplete, List<String> warnings) {
    }

    public record ProductRequest(@NotNull UUID entityId, @NotBlank String code, @NotBlank String name,
            String description, String kind, String lifecycle, UUID itemId, String repositoryUrl,
            UUID businessLineId) {
    }

    public record NewRevision(String revision, UUID copyFrom, String notes) {
    }

    public record LineRequest(UUID itemId, UUID componentProductId, UUID firmwareReleaseId, @NotNull BigDecimal quantity,
            String reference, String notes) {
    }

    public record LinesRequest(@NotNull List<@Valid LineRequest> lines, String notes) {
    }

    static final String SELECT_SQL = """
            SELECT p.id, p.legal_entity_id, p.code, p.name, p.description, p.kind, p.lifecycle, p.item_id,
                   i.code AS item_code, p.repository_url, p.business_line_id, bl.name AS business_line_name,
                   r.id AS released_revision_id, r.revision AS released_revision,
                   (SELECT count(*) FROM bom_revisions d WHERE d.product_id = p.id AND d.status = 'DRAFT')
                       AS draft_revisions,
                   (SELECT count(*) FROM engineering_changes e WHERE e.product_id = p.id
                      AND e.status IN ('DRAFT', 'SUBMITTED', 'APPROVED')) AS open_changes,
                   (SELECT count(*) FROM service_assets a WHERE p.item_id IS NOT NULL AND a.item_id = p.item_id
                      AND a.legal_entity_id = p.legal_entity_id AND a.status <> 'RETIRED') AS installed_units,
                   p.created_at
            FROM products p
            LEFT JOIN items i ON i.id = p.item_id
            LEFT JOIN business_lines bl ON bl.id = p.business_line_id
            LEFT JOIN bom_revisions r ON r.product_id = p.id AND r.status = 'RELEASED'
            """;

    static final String REVISION_SQL = """
            SELECT r.id, r.product_id, r.revision, r.status, r.notes, r.released_at, u.full_name AS released_by_name,
                   r.eco_id, e.number AS eco_number,
                   (SELECT count(*) FROM bom_lines l WHERE l.revision_id = r.id) AS line_count, r.created_at
            FROM bom_revisions r
            LEFT JOIN users u ON u.id = r.released_by
            LEFT JOIN engineering_changes e ON e.id = r.eco_id
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('engineering.read')")
    @Transactional(readOnly = true)
    public List<Product> list(@RequestParam UUID entityId, @RequestParam(required = false) String kind) {
        return jdbc.sql(SELECT_SQL + """
                 WHERE p.legal_entity_id = :entity AND (CAST(:kind AS text) IS NULL OR p.kind = :kind)
                 ORDER BY p.lifecycle = 'OBSOLETE', p.code
                """)
                .param("entity", entityId)
                .param("kind", Eng.blankToNull(kind))
                .query(Product.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('engineering.read')")
    @Transactional(readOnly = true)
    public ProductDetail get(@PathVariable UUID id) {
        Product p = find(id);
        List<Revision> revisions = jdbc.sql(REVISION_SQL + " WHERE r.product_id = :id ORDER BY r.created_at DESC")
                .param("id", id).query(Revision.class).list();
        List<WhereUsed> used = jdbc.sql("""
                SELECT pp.id AS product_id, pp.code, pp.name, r.id AS revision_id, r.revision, r.status, sum(l.quantity) AS quantity
                FROM bom_lines l JOIN bom_revisions r ON r.id = l.revision_id JOIN products pp ON pp.id = r.product_id
                WHERE l.component_product_id = :id AND r.status IN ('RELEASED', 'DRAFT')
                GROUP BY pp.id, pp.code, pp.name, r.id, r.revision, r.status
                ORDER BY pp.code, r.revision
                """).param("id", id).query(WhereUsed.class).list();
        List<ChangeSummary> changes = jdbc.sql("""
                SELECT id, number, title, status, created_at FROM engineering_changes WHERE product_id = :id
                ORDER BY created_at DESC
                """).param("id", id).query(ChangeSummary.class).list();
        List<FirmwareController.Release> firmware = jdbc.sql(FirmwareController.SELECT_SQL
                        + " WHERE f.product_id = :id ORDER BY f.created_at DESC")
                .param("id", id).query(FirmwareController.Release.class).list();
        return new ProductDetail(p, revisions, used, changes, firmware);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public ProductDetail create(@Valid @RequestBody ProductRequest r) {
        entities.require(r.entityId());
        validate(r);
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    INSERT INTO products (id, tenant_id, legal_entity_id, code, name, kind, created_by)
                    VALUES (:id, :tenant, :entity, :code, :name, :kind, :user)
                    """)
                    .param("id", id)
                    .param("tenant", TenantContext.require())
                    .param("entity", r.entityId())
                    .param("code", code(r))
                    .param("name", r.name().trim())
                    .param("kind", r.kind() == null ? "HARDWARE" : r.kind())
                    .param("user", AuthenticatedUser.userIdOrNull())
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "There is already a product " + code(r) + " in this company");
        }
        write(id, r);
        insertRevision(r.entityId(), id, "A", null);
        audit.record(AuthenticatedUser.userId(), "PRODUCT_CREATED", "product", id, Map.of("code", code(r)));
        return get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public ProductDetail update(@PathVariable UUID id, @Valid @RequestBody ProductRequest r) {
        Product p = find(id);
        if (!p.legalEntityId().equals(r.entityId())) {
            throw Eng.unprocessable("A product cannot be moved to another company");
        }
        if (!p.code().equals(code(r))) {
            throw Eng.unprocessable("The product code cannot be changed; it is printed on drawings and labels");
        }
        validate(r);
        if (r.kind() != null && !r.kind().equals(p.kind()) && p.releasedRevisionId() != null) {
            throw Eng.unprocessable("The kind of product cannot change once a revision is released");
        }
        write(id, r);
        return get(id);
    }

    private void validate(ProductRequest r) {
        if (!code(r).matches("^[A-Z0-9][A-Z0-9_./-]{1,39}$")) {
            throw Eng.unprocessable("Use 2 to 40 letters, digits, dots, dashes, slashes or underscores for the code");
        }
        if (r.kind() != null && !Eng.KINDS.contains(r.kind())) {
            throw Eng.unprocessable("Unknown kind of product " + r.kind());
        }
        if (r.lifecycle() != null && !Eng.LIFECYCLES.contains(r.lifecycle())) {
            throw Eng.unprocessable("Unknown lifecycle " + r.lifecycle());
        }
    }

    private void write(UUID id, ProductRequest r) {
        jdbc.sql("""
                UPDATE products SET name = :name, description = :description, kind = :kind,
                       lifecycle = :lifecycle, item_id = :item, repository_url = :repo, business_line_id = :line
                WHERE id = :id
                """)
                .param("id", id)
                .param("name", r.name().trim())
                .param("description", Eng.blankToNull(r.description()))
                .param("kind", r.kind() == null ? "HARDWARE" : r.kind())
                .param("lifecycle", r.lifecycle() == null ? "DESIGN" : r.lifecycle())
                .param("item", r.itemId())
                .param("repo", Eng.blankToNull(r.repositoryUrl()))
                .param("line", r.businessLineId())
                .update();
    }

    private static String code(ProductRequest r) {
        return r.code().trim().toUpperCase();
    }

    public Product find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE p.id = :id").param("id", id).query(Product.class).optional()
                .orElseThrow(() -> Eng.notFound("Product"));
    }

    // ---- revisions ---------------------------------------------------------------------------

    @GetMapping("/revisions/{revisionId}")
    @PreAuthorize("hasAuthority('engineering.read')")
    @Transactional(readOnly = true)
    public RevisionDetail revision(@PathVariable UUID revisionId) {
        Revision rev = findRevision(revisionId);
        Product p = find(rev.productId());
        Boms.Explosion x = boms.explode(p.legalEntityId(), revisionId, BigDecimal.ONE);
        return new RevisionDetail(rev, p, boms.lines(p.legalEntityId(), revisionId), x.unitCost(), x.costComplete(),
                x.warnings());
    }

    /** Every component at every level, and the stock needed to build {@code quantity} units. */
    @GetMapping("/revisions/{revisionId}/explode")
    @PreAuthorize("hasAuthority('engineering.read')")
    @Transactional(readOnly = true)
    public Boms.Explosion explode(@PathVariable UUID revisionId,
            @RequestParam(required = false, defaultValue = "1") BigDecimal quantity) {
        if (quantity.signum() <= 0) {
            throw Eng.unprocessable("Build at least one unit");
        }
        Revision rev = findRevision(revisionId);
        return boms.explode(find(rev.productId()).legalEntityId(), revisionId, quantity);
    }

    /** Starts a new draft revision, copying the lines of the released one (or another) to edit. */
    @PostMapping("/{id}/revisions")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public RevisionDetail newRevision(@PathVariable UUID id, @RequestBody(required = false) NewRevision r) {
        UUID revisionId = startRevision(id, r == null ? null : r.revision(), r == null ? null : r.copyFrom(),
                r == null ? null : r.notes());
        return revision(revisionId);
    }

    /** Creates a draft revision; used here and when a change order is raised. */
    public UUID startRevision(UUID productId, String label, UUID copyFrom, String notes) {
        Product p = find(productId);
        if ("OBSOLETE".equals(p.lifecycle())) {
            throw Eng.unprocessable(p.code() + " is obsolete");
        }
        String latest = jdbc.sql("SELECT revision FROM bom_revisions WHERE product_id = :p ORDER BY created_at DESC LIMIT 1")
                .param("p", productId).query(String.class).optional().orElse(null);
        String rev = Eng.blankToNull(label) == null ? Eng.nextRevision(latest) : label.trim().toUpperCase();
        if (!rev.matches("^[A-Z0-9][A-Z0-9.-]{0,9}$")) {
            throw Eng.unprocessable("Use up to 10 letters, digits, dots or dashes for the revision, e.g. B or 2.1");
        }
        UUID source = copyFrom != null ? copyFrom : p.releasedRevisionId();
        if (source != null && !findRevision(source).productId().equals(productId)) {
            throw Eng.unprocessable("Copy from a revision of the same product");
        }
        UUID id;
        try {
            id = insertRevision(p.legalEntityId(), productId, rev, notes);
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, p.code() + " already has a revision " + rev);
        }
        if (source != null) {
            jdbc.sql("""
                    INSERT INTO bom_lines (tenant_id, legal_entity_id, revision_id, position, item_id,
                        component_product_id, firmware_release_id, quantity, reference, notes)
                    SELECT tenant_id, legal_entity_id, :rev, position, item_id, component_product_id,
                           firmware_release_id, quantity, reference, notes
                    FROM bom_lines WHERE revision_id = :source
                    """).param("rev", id).param("source", source).update();
        }
        return id;
    }

    /** Replaces the lines of a draft revision. */
    @PutMapping("/revisions/{revisionId}/lines")
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public RevisionDetail saveLines(@PathVariable UUID revisionId, @Valid @RequestBody LinesRequest r) {
        Revision rev = requireDraft(revisionId);
        Product p = find(rev.productId());
        if (r.lines().size() > 500) {
            throw Eng.unprocessable("A BOM level can have up to 500 lines; group parts into sub-assemblies");
        }
        Set<String> seen = new HashSet<>();
        for (LineRequest l : r.lines()) {
            if ((l.itemId() == null) == (l.componentProductId() == null)) {
                throw Eng.unprocessable("Each line is either a stock item or a product");
            }
            if (l.quantity().signum() <= 0) {
                throw Eng.unprocessable("Quantities must be more than 0");
            }
            if (l.componentProductId() != null) {
                Product c = find(l.componentProductId());
                if (!c.legalEntityId().equals(p.legalEntityId())) {
                    throw Eng.unprocessable("Components must be products of the same company");
                }
                boms.requireNoCycle(p.id(), c.id());
                if (l.firmwareReleaseId() != null) {
                    UUID fwProduct = jdbc.sql("SELECT product_id FROM firmware_releases WHERE id = :id")
                            .param("id", l.firmwareReleaseId()).query(UUID.class).optional()
                            .orElseThrow(() -> Eng.notFound("Firmware release"));
                    if (!fwProduct.equals(c.id())) {
                        throw Eng.unprocessable("The firmware release must be one of " + c.code() + "'s releases");
                    }
                }
            } else if (l.firmwareReleaseId() != null) {
                throw Eng.unprocessable("Firmware can only be pinned on a product line");
            }
            String key = l.itemId() != null ? "i" + l.itemId() : "p" + l.componentProductId() + l.firmwareReleaseId();
            if (!seen.add(key + "|" + Eng.blankToNull(l.reference()))) {
                throw Eng.unprocessable("The same component is listed twice; add the quantities together");
            }
        }
        jdbc.sql("DELETE FROM bom_lines WHERE revision_id = :rev").param("rev", revisionId).update();
        int position = 0;
        for (LineRequest l : r.lines()) {
            position += 10;
            jdbc.sql("""
                    INSERT INTO bom_lines (tenant_id, legal_entity_id, revision_id, position, item_id,
                        component_product_id, firmware_release_id, quantity, reference, notes)
                    VALUES (:tenant, :entity, :rev, :pos, :item, :product, :fw, :qty, :ref, :notes)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", p.legalEntityId())
                    .param("rev", revisionId)
                    .param("pos", position)
                    .param("item", l.itemId())
                    .param("product", l.componentProductId())
                    .param("fw", l.firmwareReleaseId())
                    .param("qty", l.quantity())
                    .param("ref", Eng.blankToNull(l.reference()))
                    .param("notes", Eng.blankToNull(l.notes()))
                    .update();
        }
        if (r.notes() != null) {
            jdbc.sql("UPDATE bom_revisions SET notes = :notes WHERE id = :id")
                    .param("notes", Eng.blankToNull(r.notes())).param("id", revisionId).update();
        }
        return revision(revisionId);
    }

    @DeleteMapping("/revisions/{revisionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public void deleteRevision(@PathVariable UUID revisionId) {
        Revision rev = requireDraft(revisionId);
        boolean inChange = jdbc.sql("""
                SELECT count(*) FROM engineering_changes WHERE to_revision_id = :id OR from_revision_id = :id
                """).param("id", revisionId).query(Integer.class).single() > 0;
        if (inChange) {
            throw Eng.unprocessable("Revision " + rev.revision() + " belongs to a change order; cancel the change instead");
        }
        jdbc.sql("DELETE FROM bom_revisions WHERE id = :id").param("id", revisionId).update();
    }

    /**
     * Releases a product's first revision. Later revisions go through a change order, so
     * that everyone affected sees and approves the change.
     */
    @PostMapping("/revisions/{revisionId}/release")
    @PreAuthorize("hasAuthority('engineering.approve')")
    @Transactional
    public RevisionDetail releaseFirst(@PathVariable UUID revisionId) {
        Revision rev = requireDraft(revisionId);
        Product p = find(rev.productId());
        if (p.releasedRevisionId() != null
                || jdbc.sql("SELECT count(*) FROM bom_revisions WHERE product_id = :p AND status = 'SUPERSEDED'")
                        .param("p", p.id()).query(Integer.class).single() > 0) {
            throw Eng.unprocessable(p.code() + " already has a released revision; raise a change order to release "
                    + rev.revision());
        }
        release(p, revisionId, null);
        audit.record(AuthenticatedUser.userId(), "BOM_RELEASED", "product", p.id(),
                Map.of("code", p.code(), "revision", rev.revision()));
        return revision(revisionId);
    }

    /** Makes a draft revision the released one, superseding the previous. Callers check approval. */
    public void release(Product p, UUID revisionId, UUID ecoId) {
        boolean hasLines = jdbc.sql("SELECT count(*) FROM bom_lines WHERE revision_id = :id").param("id", revisionId)
                .query(Integer.class).single() > 0;
        if (!hasLines && !"FIRMWARE".equals(p.kind()) && !"SOFTWARE".equals(p.kind())) {
            throw Eng.unprocessable("Add at least one line before releasing the BOM");
        }
        for (Boms.RawLine l : boms.rawLines(revisionId)) {
            if (l.componentProductId() != null) {
                boms.requireNoCycle(p.id(), l.componentProductId());
            }
        }
        jdbc.sql("UPDATE bom_revisions SET status = 'SUPERSEDED' WHERE product_id = :p AND status = 'RELEASED'")
                .param("p", p.id()).update();
        jdbc.sql("""
                UPDATE bom_revisions SET status = 'RELEASED', released_at = now(), released_by = :user, eco_id = :eco
                WHERE id = :id
                """)
                .param("user", AuthenticatedUser.userIdOrNull())
                .param("eco", ecoId)
                .param("id", revisionId)
                .update();
        if ("DESIGN".equals(p.lifecycle())) {
            jdbc.sql("UPDATE products SET lifecycle = 'ACTIVE' WHERE id = :id").param("id", p.id()).update();
        }
    }

    public Revision findRevision(UUID id) {
        return jdbc.sql(REVISION_SQL + " WHERE r.id = :id").param("id", id).query(Revision.class).optional()
                .orElseThrow(() -> Eng.notFound("Revision"));
    }

    private Revision requireDraft(UUID id) {
        jdbc.sql("SELECT id FROM bom_revisions WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class)
                .optional().orElseThrow(() -> Eng.notFound("Revision"));
        Revision rev = findRevision(id);
        if (!"DRAFT".equals(rev.status())) {
            throw Eng.unprocessable("Revision " + rev.revision() + " is " + rev.status().toLowerCase()
                    + " and cannot be changed; start a new revision");
        }
        boolean submitted = jdbc.sql("""
                SELECT count(*) FROM engineering_changes WHERE to_revision_id = :id AND status IN ('SUBMITTED', 'APPROVED')
                """).param("id", id).query(Integer.class).single() > 0;
        if (submitted) {
            throw Eng.unprocessable("Revision " + rev.revision()
                    + " is under review in a change order; send the change back to draft to edit it");
        }
        return rev;
    }

    private UUID insertRevision(UUID entityId, UUID productId, String revision, String notes) {
        return jdbc.sql("""
                INSERT INTO bom_revisions (tenant_id, legal_entity_id, product_id, revision, notes, created_by)
                VALUES (:tenant, :entity, :product, :rev, :notes, :user) RETURNING id
                """)
                .param("tenant", TenantContext.require())
                .param("entity", entityId)
                .param("product", productId)
                .param("rev", revision)
                .param("notes", Eng.blankToNull(notes))
                .param("user", AuthenticatedUser.userIdOrNull())
                .query(UUID.class)
                .single();
    }
}
