package ke.nexusprism.erp.engineering;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.accounting.SequenceService;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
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
 * Engineering change orders. A change proposes a new revision of a product's BOM: it is
 * drafted (with the new revision edited as the change), submitted, approved or rejected by
 * someone with approval rights who did not raise it, and implemented, which releases the
 * new revision and supersedes the old one. The impact view shows what changes line by line,
 * the cost per unit before and after, the products that use this one, stock of parts going
 * out, and units already installed at customers.
 */
@RestController
@RequestMapping("/api/v1/engineering/changes")
public class ChangeController {

    static final Set<String> PRIORITIES = Set.of("URGENT", "NORMAL", "LOW");
    static final Set<String> DISPOSITIONS = Set.of("NEXT_BUILD", "REWORK_STOCK", "RETROFIT_FIELD");

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final SequenceService sequences;
    private final ProductController products;
    private final Boms boms;
    private final AuditService audit;

    public ChangeController(JdbcClient jdbc, LegalEntityRepository entities, SequenceService sequences,
            ProductController products, Boms boms, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.sequences = sequences;
        this.products = products;
        this.boms = boms;
        this.audit = audit;
    }

    public record Change(UUID id, UUID legalEntityId, String number, UUID productId, String productCode,
            String productName, String title, String reason, String description, String priority, String disposition,
            UUID fromRevisionId, String fromRevision, UUID toRevisionId, String toRevision, String status,
            UUID requestedBy, String requestedByName, OffsetDateTime submittedAt, String decidedByName,
            OffsetDateTime decidedAt, String decisionNote, OffsetDateTime implementedAt, OffsetDateTime createdAt) {
    }

    /** A line that differs between the released revision and the proposed one. */
    public record LineChange(String change, String type, String code, String name, BigDecimal quantityBefore,
            BigDecimal quantityAfter, String firmwareBefore, String firmwareAfter, String referenceBefore,
            String referenceAfter, BigDecimal unitCost, BigDecimal stockOnHand) {
    }

    public record Impact(List<LineChange> lines, BigDecimal unitCostBefore, BigDecimal unitCostAfter,
            boolean costComplete, List<ProductController.WhereUsed> usedIn, int installedUnits,
            int installedCustomers, List<String> warnings) {
    }

    public record ChangeDetail(Change change, Impact impact, boolean canDecide) {
    }

    public record ChangeRequest(@NotNull UUID productId, @NotBlank String title, @NotBlank String reason,
            String description, String priority, String disposition, UUID toRevisionId) {
    }

    public record Decision(String note) {
    }

    static final String SELECT_SQL = """
            SELECT e.id, e.legal_entity_id, e.number, e.product_id, p.code AS product_code, p.name AS product_name,
                   e.title, e.reason, e.description, e.priority, e.disposition, e.from_revision_id,
                   fr.revision AS from_revision, e.to_revision_id, tr.revision AS to_revision, e.status,
                   e.requested_by, ru.full_name AS requested_by_name, e.submitted_at, du.full_name AS decided_by_name,
                   e.decided_at, e.decision_note, e.implemented_at, e.created_at
            FROM engineering_changes e
            JOIN products p ON p.id = e.product_id
            LEFT JOIN bom_revisions fr ON fr.id = e.from_revision_id
            JOIN bom_revisions tr ON tr.id = e.to_revision_id
            LEFT JOIN users ru ON ru.id = e.requested_by
            LEFT JOIN users du ON du.id = e.decided_by
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('engineering.read')")
    @Transactional(readOnly = true)
    public List<Change> list(@RequestParam UUID entityId, @RequestParam(required = false) String status) {
        return jdbc.sql(SELECT_SQL + """
                 WHERE e.legal_entity_id = :entity AND (CAST(:status AS text) IS NULL OR e.status = :status)
                 ORDER BY CASE e.status WHEN 'SUBMITTED' THEN 0 WHEN 'APPROVED' THEN 1 WHEN 'DRAFT' THEN 2 ELSE 3 END,
                          e.created_at DESC
                """).param("entity", entityId).param("status", Eng.blankToNull(status)).query(Change.class).list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('engineering.read')")
    @Transactional(readOnly = true)
    public ChangeDetail get(@PathVariable UUID id) {
        Change c = find(id);
        boolean canDecide = Eng.has("engineering.approve") && !Objects.equals(c.requestedBy(), AuthenticatedUser.userId());
        return new ChangeDetail(c, impact(c), canDecide);
    }

    /** Raises a change. Without a revision given, a new draft revision is started from the released one. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public ChangeDetail create(@Valid @RequestBody ChangeRequest r) {
        ProductController.Product p = products.find(r.productId());
        entities.require(p.legalEntityId());
        validate(r);
        UUID to = r.toRevisionId();
        if (to == null) {
            to = products.startRevision(p.id(), null, null, "Drafted for change: " + r.title().trim());
        } else {
            ProductController.Revision rev = products.findRevision(to);
            if (!rev.productId().equals(p.id()) || !"DRAFT".equals(rev.status())) {
                throw Eng.unprocessable("Choose a draft revision of " + p.code());
            }
        }
        boolean taken = jdbc.sql("""
                SELECT count(*) FROM engineering_changes WHERE to_revision_id = :rev AND status NOT IN ('REJECTED', 'CANCELLED')
                """).param("rev", to).query(Integer.class).single() > 0;
        if (taken) {
            throw Eng.unprocessable("That revision already belongs to another open change");
        }
        UUID id = jdbc.sql("""
                INSERT INTO engineering_changes (tenant_id, legal_entity_id, number, product_id, title, reason, description,
                    priority, disposition, from_revision_id, to_revision_id, requested_by)
                VALUES (:tenant, :entity, :number, :product, :title, :reason, :description, :priority, :disposition,
                    :from, :to, :user) RETURNING id
                """)
                .param("tenant", TenantContext.require())
                .param("entity", p.legalEntityId())
                .param("number", sequences.next(p.legalEntityId(), "ECO"))
                .param("product", p.id())
                .param("title", r.title().trim())
                .param("reason", r.reason().trim())
                .param("description", Eng.blankToNull(r.description()))
                .param("priority", r.priority() == null ? "NORMAL" : r.priority())
                .param("disposition", r.disposition() == null ? "NEXT_BUILD" : r.disposition())
                .param("from", p.releasedRevisionId())
                .param("to", to)
                .param("user", AuthenticatedUser.userIdOrNull())
                .query(UUID.class)
                .single();
        audit.record(AuthenticatedUser.userId(), "ECO_CREATED", "engineering_change", id, Map.of("product", p.code()));
        return get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public ChangeDetail update(@PathVariable UUID id, @Valid @RequestBody ChangeRequest r) {
        Change c = lock(id);
        if (!"DRAFT".equals(c.status())) {
            throw Eng.unprocessable(c.number() + " is " + c.status().toLowerCase() + " and cannot be edited");
        }
        if (!c.productId().equals(r.productId())) {
            throw Eng.unprocessable("A change cannot be moved to another product; cancel it and raise a new one");
        }
        validate(r);
        jdbc.sql("""
                UPDATE engineering_changes SET title = :title, reason = :reason, description = :description,
                       priority = :priority, disposition = :disposition
                WHERE id = :id
                """)
                .param("id", id)
                .param("title", r.title().trim())
                .param("reason", r.reason().trim())
                .param("description", Eng.blankToNull(r.description()))
                .param("priority", r.priority() == null ? "NORMAL" : r.priority())
                .param("disposition", r.disposition() == null ? "NEXT_BUILD" : r.disposition())
                .update();
        return get(id);
    }

    @PostMapping("/{id}/submit")
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public ChangeDetail submit(@PathVariable UUID id) {
        Change c = requireStatus(id, "DRAFT");
        Impact impact = impact(c);
        if (impact.lines().isEmpty()) {
            throw Eng.unprocessable("Revision " + c.toRevision() + " is the same as the released one; edit its BOM first");
        }
        move(c, "SUBMITTED", "submitted_at = now()", null);
        return get(id);
    }

    /** Sends a submitted change back to its author to edit. */
    @PostMapping("/{id}/return")
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public ChangeDetail sendBack(@PathVariable UUID id, @RequestBody(required = false) Decision d) {
        Change c = requireStatus(id, "SUBMITTED");
        move(c, "DRAFT", "submitted_at = NULL", d == null ? null : Eng.blankToNull(d.note()));
        return get(id);
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAuthority('engineering.approve')")
    @Transactional
    public ChangeDetail approve(@PathVariable UUID id, @RequestBody(required = false) Decision d) {
        Change c = requireStatus(id, "SUBMITTED");
        requireNotOwn(c);
        move(c, "APPROVED", "decided_by = :user, decided_at = now()", d == null ? null : Eng.blankToNull(d.note()));
        return get(id);
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAuthority('engineering.approve')")
    @Transactional
    public ChangeDetail reject(@PathVariable UUID id, @RequestBody Decision d) {
        Change c = requireStatus(id, "SUBMITTED");
        requireNotOwn(c);
        String note = d == null ? null : Eng.blankToNull(d.note());
        if (note == null) {
            throw Eng.unprocessable("Say why the change is rejected");
        }
        move(c, "REJECTED", "decided_by = :user, decided_at = now()", note);
        return get(id);
    }

    /** Releases the approved revision, superseding the one it was raised against. */
    @PostMapping("/{id}/implement")
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public ChangeDetail implement(@PathVariable UUID id) {
        Change c = requireStatus(id, "APPROVED");
        ProductController.Product p = products.find(c.productId());
        if (!Objects.equals(p.releasedRevisionId(), c.fromRevisionId())) {
            throw Eng.unprocessable("Revision " + p.releasedRevision() + " of " + p.code() + " was released after this"
                    + " change was raised against " + (c.fromRevision() == null ? "no revision" : c.fromRevision())
                    + ". Raise the change again against the current revision");
        }
        products.release(p, c.toRevisionId(), c.id());
        move(c, "IMPLEMENTED", "implemented_at = now()", null);
        audit.record(AuthenticatedUser.userId(), "BOM_RELEASED", "product", p.id(),
                Map.of("code", p.code(), "revision", c.toRevision(), "change", c.number()));
        return get(id);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('engineering.manage')")
    @Transactional
    public ChangeDetail cancel(@PathVariable UUID id) {
        Change c = lock(id);
        if (!Set.of("DRAFT", "SUBMITTED", "APPROVED").contains(c.status())) {
            throw Eng.unprocessable(c.number() + " is already " + c.status().toLowerCase());
        }
        move(c, "CANCELLED", null, null);
        return get(id);
    }

    // ---- impact ---------------------------------------------------------------------------

    Impact impact(Change c) {
        UUID entity = c.legalEntityId();
        List<Boms.Line> before = c.fromRevisionId() == null ? List.of() : boms.lines(entity, c.fromRevisionId());
        List<Boms.Line> after = boms.lines(entity, c.toRevisionId());
        Map<String, Boms.Line> b = new HashMap<>();
        before.forEach(l -> b.put(key(l), l));
        Map<String, Boms.Line> a = new HashMap<>();
        after.forEach(l -> a.put(key(l), l));
        List<LineChange> changes = new ArrayList<>();
        for (Boms.Line l : after) {
            Boms.Line old = b.get(key(l));
            if (old == null) {
                changes.add(change("ADDED", null, l, entity));
            } else if (old.quantity().compareTo(l.quantity()) != 0
                    || !Objects.equals(old.firmwareReleaseId(), l.firmwareReleaseId())
                    || !Objects.equals(old.reference(), l.reference())) {
                changes.add(change("CHANGED", old, l, entity));
            }
        }
        for (Boms.Line l : before) {
            if (!a.containsKey(key(l))) {
                changes.add(change("REMOVED", l, null, entity));
            }
        }
        Boms.Explosion xa = boms.explode(entity, c.toRevisionId(), BigDecimal.ONE);
        BigDecimal costBefore = null;
        boolean complete = xa.costComplete();
        if (c.fromRevisionId() != null) {
            Boms.Explosion xb = boms.explode(entity, c.fromRevisionId(), BigDecimal.ONE);
            costBefore = xb.unitCost();
            complete = complete && xb.costComplete();
        }
        ProductController.ProductDetail pd = products.get(c.productId());
        List<ProductController.WhereUsed> usedIn = pd.whereUsed().stream()
                .filter(w -> "RELEASED".equals(w.status())).toList();
        int customers = pd.product().itemId() == null ? 0 : jdbc.sql("""
                SELECT count(DISTINCT customer_id) FROM service_assets
                WHERE legal_entity_id = :entity AND item_id = :item AND status <> 'RETIRED'
                """).param("entity", entity).param("item", pd.product().itemId()).query(Integer.class).single();
        List<String> warnings = new ArrayList<>(xa.warnings());
        if ("RETROFIT_FIELD".equals(c.disposition()) && pd.product().installedUnits() > 0) {
            warnings.add(pd.product().installedUnits() + " installed unit(s) at " + customers
                    + " customer(s) will need a site visit to retrofit");
        }
        return new Impact(changes, costBefore, xa.unitCost(), complete, usedIn, pd.product().installedUnits(),
                customers, warnings);
    }

    private LineChange change(String kind, Boms.Line before, Boms.Line after, UUID entity) {
        Boms.Line l = after != null ? after : before;
        BigDecimal onHand = l.itemId() == null ? null : jdbc.sql("""
                SELECT coalesce(sum(quantity), 0) FROM stock_balances WHERE legal_entity_id = :entity AND item_id = :item
                """).param("entity", entity).param("item", l.itemId()).query(BigDecimal.class).single();
        return new LineChange(kind, l.type(), l.code(), l.name(),
                before == null ? null : before.quantity(), after == null ? null : after.quantity(),
                before == null ? null : before.firmwareVersion(), after == null ? null : after.firmwareVersion(),
                before == null ? null : before.reference(), after == null ? null : after.reference(),
                l.unitCost(), onHand);
    }

    private static String key(Boms.Line l) {
        return l.itemId() != null ? "i" + l.itemId() : "p" + l.componentProductId();
    }

    // ---- helpers ---------------------------------------------------------------------------

    private void validate(ChangeRequest r) {
        if (r.priority() != null && !PRIORITIES.contains(r.priority())) {
            throw Eng.unprocessable("Priority is URGENT, NORMAL or LOW");
        }
        if (r.disposition() != null && !DISPOSITIONS.contains(r.disposition())) {
            throw Eng.unprocessable("Choose what happens to units already built: next build, rework stock or retrofit");
        }
    }

    private void requireNotOwn(Change c) {
        if (Objects.equals(c.requestedBy(), AuthenticatedUser.userId())) {
            throw Eng.forbidden("You raised " + c.number() + ", so someone else must approve or reject it");
        }
    }

    private void move(Change c, String to, String extra, String note) {
        jdbc.sql("UPDATE engineering_changes SET status = :to" + (extra == null ? "" : ", " + extra)
                        + (note == null ? "" : ", decision_note = :note") + " WHERE id = :id")
                .param("to", to)
                .param("user", AuthenticatedUser.userIdOrNull())
                .param("note", note)
                .param("id", c.id())
                .update();
        audit.record(AuthenticatedUser.userId(), "ECO_" + to, "engineering_change", c.id(), Map.of("number", c.number()));
    }

    private Change requireStatus(UUID id, String status) {
        Change c = lock(id);
        if (!status.equals(c.status())) {
            throw Eng.unprocessable(c.number() + " is " + c.status().toLowerCase());
        }
        return c;
    }

    Change find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE e.id = :id").param("id", id).query(Change.class).optional()
                .orElseThrow(() -> Eng.notFound("Change"));
    }

    private Change lock(UUID id) {
        jdbc.sql("SELECT id FROM engineering_changes WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class)
                .optional().orElseThrow(() -> Eng.notFound("Change"));
        return find(id);
    }
}
