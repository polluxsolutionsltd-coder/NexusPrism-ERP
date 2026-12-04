package ke.nexusprism.erp.service;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
 * The installed base: what each company has installed at customer sites and supports. Assets
 * are added by hand or pulled from a signed project handover.
 */
@RestController
@RequestMapping("/api/v1/service/assets")
public class AssetController {

    public static final List<String> CATEGORIES = List.of("CABLING", "NETWORK", "SERVER", "RACK", "POWER", "COOLING",
            "SECURITY", "WEIGHING", "INSTRUMENT", "SOFTWARE", "OTHER");
    static final List<String> STATUSES = List.of("ACTIVE", "UNDER_REPAIR", "RETIRED");

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final SequenceService sequences;
    private final AuditService audit;

    public AssetController(JdbcClient jdbc, LegalEntityRepository entities, SequenceService sequences,
            AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.sequences = sequences;
        this.audit = audit;
    }

    public record Asset(UUID id, UUID legalEntityId, String number, UUID customerId, String customerName, String name,
            String category, String site, String location, String manufacturer, String model, String serial,
            UUID itemId, String itemCode, UUID projectId, String projectNumber, UUID handoverId, String handoverNumber,
            LocalDate installedOn, LocalDate warrantyUntil, boolean underWarranty, String status, String notes,
            String contractNumbers, String deviceId, String health, java.time.OffsetDateTime lastSeenAt) {
    }

    public record ContractRef(UUID id, String number, String title, String kind, LocalDate startDate,
            LocalDate endDate, String status) {
    }

    public record AssetDetail(Asset asset, List<ContractRef> contracts) {
    }

    public record AssetRequest(@NotNull UUID entityId, @NotNull UUID customerId, @NotBlank String name,
            String category, String site, String location, String manufacturer, String model, String serial,
            UUID itemId, UUID projectId, LocalDate installedOn, LocalDate warrantyUntil, String status, String notes) {
    }

    public record FromHandoverRequest(@NotNull UUID handoverId) {
    }

    public record FromHandoverResult(int added, int alreadyListed, List<Asset> assets) {
    }

    /** Contracts that cover an asset today: active, started and not ended. */
    static final String LIVE_CONTRACT = """
            c.status = 'ACTIVE' AND c.start_date <= current_date AND (c.end_date IS NULL OR c.end_date >= current_date)
            """;

    static final String SELECT_SQL = """
            SELECT a.id, a.legal_entity_id, a.number, a.customer_id, cu.name AS customer_name, a.name, a.category,
                   a.site, a.location, a.manufacturer, a.model, a.serial, a.item_id, i.code AS item_code, a.project_id,
                   p.number AS project_number, a.handover_id, h.number AS handover_number, a.installed_on,
                   a.warranty_until, coalesce(a.warranty_until >= current_date, false) AS under_warranty, a.status,
                   a.notes,
                   (SELECT string_agg(c.number, ', ' ORDER BY c.number)
                      FROM service_contract_assets ca JOIN service_contracts c ON c.id = ca.contract_id
                     WHERE ca.asset_id = a.id AND %s) AS contract_numbers,
                   a.device_id, a.health, a.last_seen_at
            FROM service_assets a
            JOIN customers cu ON cu.id = a.customer_id
            LEFT JOIN items i ON i.id = a.item_id
            LEFT JOIN projects p ON p.id = a.project_id
            LEFT JOIN project_handovers h ON h.id = a.handover_id
            """.formatted(LIVE_CONTRACT);

    @GetMapping
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<Asset> list(@RequestParam UUID entityId, @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String status, @RequestParam(required = false) String category,
            @RequestParam(required = false) String q, @RequestParam(required = false) Boolean uncovered) {
        entities.require(entityId);
        return jdbc.sql(SELECT_SQL + """
                WHERE a.legal_entity_id = :entity
                  AND (CAST(:customer AS uuid) IS NULL OR a.customer_id = :customer)
                  AND (CAST(:status AS text) IS NULL OR a.status = :status)
                  AND (CAST(:category AS text) IS NULL OR a.category = :category)
                  AND (CAST(:q AS text) IS NULL OR concat_ws(' ', a.number, a.name, a.site, a.location, a.serial,
                        a.model, a.manufacturer, cu.name) ILIKE '%' || :q || '%')
                  AND (NOT :uncovered OR NOT EXISTS (
                        SELECT 1 FROM service_contract_assets ca JOIN service_contracts c ON c.id = ca.contract_id
                        WHERE ca.asset_id = a.id AND\s""" + LIVE_CONTRACT + """
                      ))
                ORDER BY cu.name, a.site NULLS FIRST, a.number
                LIMIT 1000
                """)
                .param("entity", entityId)
                .param("customer", customerId)
                .param("status", Svc.blankToNull(status))
                .param("category", Svc.blankToNull(category))
                .param("q", Svc.blankToNull(q))
                .param("uncovered", Boolean.TRUE.equals(uncovered))
                .query(Asset.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public AssetDetail get(@PathVariable UUID id) {
        Asset a = find(id);
        List<ContractRef> contracts = jdbc.sql("""
                SELECT c.id, c.number, c.title, c.kind, c.start_date, c.end_date, c.status
                FROM service_contract_assets ca JOIN service_contracts c ON c.id = ca.contract_id
                WHERE ca.asset_id = :id ORDER BY c.start_date DESC
                """)
                .param("id", id)
                .query(ContractRef.class)
                .list();
        return new AssetDetail(a, contracts);
    }

    Asset find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE a.id = :id").param("id", id).query(Asset.class).optional()
                .orElseThrow(() -> Svc.notFound("Asset"));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public AssetDetail create(@Valid @RequestBody AssetRequest r) {
        entities.require(r.entityId());
        validate(r);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO service_assets (id, tenant_id, legal_entity_id, number, customer_id, name, category, site,
                    location, manufacturer, model, serial, item_id, project_id, installed_on, warranty_until, status,
                    notes, created_by)
                VALUES (:id, :tenant, :entity, :number, :customer, :name, :category, :site, :location, :manufacturer,
                    :model, :serial, :item, :project, :installed, :warranty, :status, :notes, :user)
                """)
                .params(params(r))
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", r.entityId())
                .param("number", sequences.next(r.entityId(), "AST"))
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
        return get(id);
    }

    /** Anyone who maintains assets can correct any field except the company. */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public AssetDetail update(@PathVariable UUID id, @Valid @RequestBody AssetRequest r) {
        Asset current = find(id);
        validate(r);
        if (!current.customerId().equals(r.customerId()) && countContracts(id) > 0) {
            throw Svc.unprocessable("This asset is on a service contract, so its customer cannot change");
        }
        jdbc.sql("""
                UPDATE service_assets SET customer_id = :customer, name = :name, category = :category, site = :site,
                       location = :location, manufacturer = :manufacturer, model = :model, serial = :serial,
                       item_id = :item, project_id = :project, installed_on = :installed, warranty_until = :warranty,
                       status = :status, notes = :notes
                WHERE id = :id
                """)
                .params(params(r))
                .param("id", id)
                .update();
        audit.record(AuthenticatedUser.userId(), "ASSET_UPDATED", "service_asset", id, Map.of("number", current.number()));
        return get(id);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public void delete(@PathVariable UUID id) {
        Asset a = find(id);
        if (countContracts(id) > 0) {
            throw Svc.unprocessable(a.number() + " is on a service contract. Take it off the contract, or mark it retired");
        }
        if (inUseElsewhere(id)) {
            throw Svc.unprocessable(a.number() + " has service history. Mark it retired instead");
        }
        jdbc.sql("DELETE FROM service_assets WHERE id = :id").param("id", id).update();
        audit.record(AuthenticatedUser.userId(), "ASSET_DELETED", "service_asset", id, Map.of("number", a.number()));
    }

    /** Whether tickets or other service records point at it. */
    boolean inUseElsewhere(UUID id) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM service_tickets WHERE asset_id = :id)
                    OR EXISTS (SELECT 1 FROM maintenance_plans WHERE asset_id = :id)
                    OR EXISTS (SELECT 1 FROM maintenance_visits WHERE asset_id = :id)
                    OR EXISTS (SELECT 1 FROM service_returns WHERE asset_id = :id)
                """).param("id", id).query(Boolean.class).single();
    }

    /**
     * Adds a signed handover's equipment to the installed base: each rack and the equipment in
     * it, serial numbers issued to the project, and one entry for the project's cabling. Anything
     * already listed is left alone, so this can be run again after more work is handed over.
     */
    @PostMapping("/from-handover")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public FromHandoverResult fromHandover(@Valid @RequestBody FromHandoverRequest r) {
        var h = jdbc.sql("""
                SELECT h.id, h.legal_entity_id, h.number, h.status, h.handover_date, h.warranty_until, p.id AS project_id,
                       p.customer_id, p.name AS project_name
                FROM project_handovers h JOIN projects p ON p.id = h.project_id WHERE h.id = :id
                """)
                .param("id", r.handoverId())
                .query((rs, n) -> new Handover(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                        rs.getString("number"), rs.getString("status"), rs.getObject("handover_date", LocalDate.class),
                        rs.getObject("warranty_until", LocalDate.class), rs.getObject("project_id", UUID.class),
                        rs.getObject("customer_id", UUID.class), rs.getString("project_name")))
                .optional()
                .orElseThrow(() -> Svc.notFound("Handover"));
        if (!h.status().equals("SIGNED")) {
            throw Svc.unprocessable("Handover " + h.number() + " has not been signed yet");
        }
        if (h.customerId() == null) {
            throw Svc.unprocessable("This is a company project with no customer");
        }
        List<Candidate> candidates = new java.util.ArrayList<>();
        // Racks, then what is in them.
        candidates.addAll(jdbc.sql("""
                SELECT 'rack:' || r.id AS ref, 'Rack ' || r.code || ' (' || r.units || 'U)' AS name, 'RACK' AS category,
                       z.code || ' · ' || z.name AS location, NULL::text AS serial, NULL::uuid AS serial_id,
                       NULL::uuid AS item_id
                FROM build_racks r JOIN build_zones z ON z.id = r.zone_id
                WHERE r.project_id = :project ORDER BY z.code, r.code
                """)
                .param("project", h.projectId())
                .query(Candidate.class)
                .list());
        candidates.addAll(jdbc.sql("""
                SELECT 'rack-item:' || ri.id AS ref, ri.label AS name,
                       CASE ri.kind WHEN 'PATCH_PANEL' THEN 'CABLING' WHEN 'SWITCH' THEN 'NETWORK'
                            WHEN 'SERVER' THEN 'SERVER' WHEN 'STORAGE' THEN 'SERVER' WHEN 'PDU' THEN 'POWER'
                            WHEN 'UPS' THEN 'POWER' WHEN 'CABLE_MANAGER' THEN 'RACK' WHEN 'SHELF' THEN 'RACK'
                            ELSE 'OTHER' END AS category,
                       z.code || ' · rack ' || r.code || ' · U' || ri.position AS location, s.serial, ri.serial_id,
                       coalesce(ri.item_id, s.item_id) AS item_id
                FROM build_rack_items ri JOIN build_racks r ON r.id = ri.rack_id JOIN build_zones z ON z.id = r.zone_id
                LEFT JOIN serial_numbers s ON s.id = ri.serial_id
                WHERE r.project_id = :project ORDER BY z.code, r.code, ri.position DESC
                """)
                .param("project", h.projectId())
                .query(Candidate.class)
                .list());
        // Serial-numbered units issued to the project and not already in a rack.
        candidates.addAll(jdbc.sql("""
                SELECT 'serial:' || s.id AS ref, i.name AS name, 'OTHER' AS category, NULL::text AS location, s.serial,
                       s.id AS serial_id, s.item_id
                FROM serial_numbers s JOIN items i ON i.id = s.item_id
                WHERE s.project_id = :project AND s.status = 'ISSUED'
                  AND NOT EXISTS (SELECT 1 FROM build_rack_items ri WHERE ri.serial_id = s.id)
                ORDER BY i.name, s.serial
                """)
                .param("project", h.projectId())
                .query(Candidate.class)
                .list());
        // The cabling, as one entry.
        candidates.addAll(jdbc.sql("""
                SELECT 'cabling:' || :project AS ref,
                       'Structured cabling: ' || count(*) || ' links, ' || count(*) FILTER (WHERE status = 'PASSED')
                           || ' passed' AS name,
                       'CABLING' AS category, NULL::text AS location, NULL::text AS serial, NULL::uuid AS serial_id,
                       NULL::uuid AS item_id
                FROM build_links WHERE project_id = :project HAVING count(*) > 0
                """)
                .param("project", h.projectId())
                .query(Candidate.class)
                .list());

        int added = 0;
        int already = 0;
        List<UUID> ids = new java.util.ArrayList<>();
        for (Candidate c : candidates) {
            boolean listed = jdbc.sql("""
                    SELECT count(*) > 0 FROM service_assets
                    WHERE source_ref = :ref OR (CAST(:serial AS uuid) IS NOT NULL AND serial_id = :serial)
                    """)
                    .param("ref", c.ref())
                    .param("serial", c.serialId())
                    .query(Boolean.class)
                    .single();
            if (listed) {
                already++;
                continue;
            }
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                    INSERT INTO service_assets (id, tenant_id, legal_entity_id, number, customer_id, name, category,
                        site, location, serial, item_id, serial_id, project_id, handover_id, source_ref, installed_on,
                        warranty_until, created_by)
                    VALUES (:id, :tenant, :entity, :number, :customer, :name, :category, :site, :location, :serial,
                        :item, :serialId, :project, :handover, :ref, :installed, :warranty, :user)
                    """)
                    .param("id", id)
                    .param("tenant", TenantContext.require())
                    .param("entity", h.legalEntityId())
                    .param("number", sequences.next(h.legalEntityId(), "AST"))
                    .param("customer", h.customerId())
                    .param("name", c.name())
                    .param("category", c.category())
                    .param("site", h.projectName())
                    .param("location", c.location())
                    .param("serial", c.serial())
                    .param("item", c.itemId())
                    .param("serialId", c.serialId())
                    .param("project", h.projectId())
                    .param("handover", h.id())
                    .param("ref", c.ref())
                    .param("installed", h.handoverDate())
                    .param("warranty", h.warrantyUntil())
                    .param("user", AuthenticatedUser.userIdOrNull())
                    .update();
            ids.add(id);
            added++;
        }
        if (added > 0) {
            audit.record(AuthenticatedUser.userId(), "ASSETS_FROM_HANDOVER", "project_handover", h.id(),
                    Map.of("handover", h.number(), "added", added));
        }
        List<Asset> assets = ids.isEmpty() ? List.of()
                : jdbc.sql(SELECT_SQL + " WHERE a.id IN (:ids) ORDER BY a.number").param("ids", ids)
                        .query(Asset.class).list();
        return new FromHandoverResult(added, already, assets);
    }

    record Handover(UUID id, UUID legalEntityId, String number, String status, LocalDate handoverDate,
            LocalDate warrantyUntil, UUID projectId, UUID customerId, String projectName) {
    }

    record Candidate(String ref, String name, String category, String location, String serial, UUID serialId,
            UUID itemId) {
    }

    private int countContracts(UUID id) {
        return jdbc.sql("SELECT count(*) FROM service_contract_assets WHERE asset_id = :id").param("id", id)
                .query(Integer.class).single();
    }

    private void validate(AssetRequest r) {
        Svc.requireCustomer(jdbc, r.customerId());
        if (r.category() != null && !CATEGORIES.contains(r.category())) {
            throw Svc.unprocessable("Unknown category " + r.category());
        }
        if (r.status() != null && !STATUSES.contains(r.status())) {
            throw Svc.unprocessable("Unknown status " + r.status());
        }
        if (r.projectId() != null) {
            boolean ok = jdbc.sql("SELECT count(*) > 0 FROM projects WHERE id = :id AND legal_entity_id = :entity")
                    .param("id", r.projectId()).param("entity", r.entityId()).query(Boolean.class).single();
            if (!ok) {
                throw Svc.unprocessable("That project is not in this company");
            }
        }
    }

    private static Map<String, Object> params(AssetRequest r) {
        var m = new HashMap<String, Object>();
        m.put("customer", r.customerId());
        m.put("name", r.name().trim());
        m.put("category", r.category() == null ? "OTHER" : r.category());
        m.put("site", Svc.blankToNull(r.site()));
        m.put("location", Svc.blankToNull(r.location()));
        m.put("manufacturer", Svc.blankToNull(r.manufacturer()));
        m.put("model", Svc.blankToNull(r.model()));
        m.put("serial", Svc.blankToNull(r.serial()));
        m.put("item", r.itemId());
        m.put("project", r.projectId());
        m.put("installed", r.installedOn());
        m.put("warranty", r.warrantyUntil());
        m.put("status", r.status() == null ? "ACTIVE" : r.status());
        m.put("notes", Svc.blankToNull(r.notes()));
        return m;
    }
}
