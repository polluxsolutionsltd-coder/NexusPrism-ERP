package ke.nexusprism.erp.projects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * A cabling or data centre build: zones with power and cooling capacity, racks with their
 * equipment by U position, and the port schedule of every cable link.
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/build")
public class BuildController {

    static final Set<String> ZONE_KINDS = Set.of("DATA_HALL", "COMMS_ROOM", "FLOOR", "OUTDOOR", "OTHER");
    static final Set<String> ITEM_KINDS = Set.of("PATCH_PANEL", "SWITCH", "SERVER", "STORAGE", "PDU", "UPS",
            "CABLE_MANAGER", "SHELF", "OTHER");
    static final Set<String> MEDIA = Set.of("CAT6", "CAT6A", "CAT7", "OM3", "OM4", "OS2", "COAX", "OTHER");
    static final Set<String> LINK_STATUSES = Set.of("PLANNED", "INSTALLED", "PASSED", "FAILED");

    private final JdbcClient jdbc;

    public BuildController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- views -------------------------------------------------------------------------------

    public record Zone(UUID id, String code, String name, String kind, BigDecimal powerCapacityKw,
            BigDecimal coolingCapacityKw, String notes, int racks, BigDecimal loadKw) {
    }

    public record RackItem(UUID id, UUID rackId, int position, int height, String kind, String label, UUID itemId,
            String itemCode, UUID serialId, String serial, int powerWatts, Integer ports) {
    }

    public record Rack(UUID id, UUID zoneId, String zoneCode, String code, int units, BigDecimal powerBudgetKw,
            String notes, int usedUnits, BigDecimal loadKw, List<RackItem> items) {
    }

    public record LinkCounts(int total, int planned, int installed, int passed, int failed) {
    }

    public record Build(List<Zone> zones, List<Rack> racks, LinkCounts links) {
    }

    public record Link(UUID id, String label, UUID rackId, String rackCode, String panel, String port,
            String toLocation, String media, BigDecimal lengthM, String status, UUID certificateId,
            String certificateNumber) {
    }

    @GetMapping
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public Build get(@PathVariable UUID projectId) {
        Delivery.project(jdbc, projectId);
        List<RackItem> items = jdbc.sql("""
                SELECT ri.id, ri.rack_id, ri.position, ri.height, ri.kind, ri.label, ri.item_id, i.code AS item_code,
                       ri.serial_id, sn.serial, ri.power_watts, ri.ports
                FROM build_rack_items ri
                JOIN build_racks r ON r.id = ri.rack_id
                LEFT JOIN items i ON i.id = ri.item_id
                LEFT JOIN serial_numbers sn ON sn.id = ri.serial_id
                WHERE r.project_id = :id
                ORDER BY ri.position DESC
                """)
                .param("id", projectId)
                .query(RackItem.class)
                .list();
        Map<UUID, List<RackItem>> byRack = new HashMap<>();
        for (RackItem i : items) {
            byRack.computeIfAbsent(i.rackId(), k -> new ArrayList<>()).add(i);
        }
        List<Rack> racks = jdbc.sql("""
                SELECT r.id, r.zone_id, z.code AS zone_code, r.code, r.units, r.power_budget_kw, r.notes
                FROM build_racks r JOIN build_zones z ON z.id = r.zone_id
                WHERE r.project_id = :id ORDER BY z.code, r.code
                """)
                .param("id", projectId)
                .query((rs, n) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    List<RackItem> its = byRack.getOrDefault(id, List.of());
                    int used = its.stream().mapToInt(RackItem::height).sum();
                    BigDecimal load = kw(its.stream().mapToInt(RackItem::powerWatts).sum());
                    return new Rack(id, rs.getObject("zone_id", UUID.class), rs.getString("zone_code"),
                            rs.getString("code"), rs.getInt("units"), rs.getBigDecimal("power_budget_kw"),
                            rs.getString("notes"), used, load, its);
                })
                .list();
        List<Zone> zones = jdbc.sql("""
                SELECT z.id, z.code, z.name, z.kind, z.power_capacity_kw, z.cooling_capacity_kw, z.notes,
                       (SELECT count(*) FROM build_racks r WHERE r.zone_id = z.id) AS racks,
                       round(coalesce((SELECT sum(ri.power_watts) FROM build_rack_items ri
                                       JOIN build_racks r ON r.id = ri.rack_id WHERE r.zone_id = z.id), 0) / 1000.0, 2)
                           AS load_kw
                FROM build_zones z WHERE z.project_id = :id ORDER BY z.code
                """)
                .param("id", projectId)
                .query(Zone.class)
                .list();
        LinkCounts counts = jdbc.sql("""
                SELECT count(*) AS total, count(*) FILTER (WHERE status = 'PLANNED') AS planned,
                       count(*) FILTER (WHERE status = 'INSTALLED') AS installed,
                       count(*) FILTER (WHERE status = 'PASSED') AS passed,
                       count(*) FILTER (WHERE status = 'FAILED') AS failed
                FROM build_links WHERE project_id = :id
                """)
                .param("id", projectId)
                .query(LinkCounts.class)
                .single();
        return new Build(zones, racks, counts);
    }

    private static BigDecimal kw(int watts) {
        return BigDecimal.valueOf(watts).divide(BigDecimal.valueOf(1000), 2, RoundingMode.HALF_UP);
    }

    // ---- zones -------------------------------------------------------------------------------

    public record ZoneRequest(@NotBlank String code, @NotBlank String name, String kind, BigDecimal powerCapacityKw,
            BigDecimal coolingCapacityKw, String notes) {
    }

    @PostMapping("/zones")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Build addZone(@PathVariable UUID projectId, @Valid @RequestBody ZoneRequest r) {
        var p = Delivery.project(jdbc, projectId);
        zoneParams(r);
        try {
            jdbc.sql("""
                    INSERT INTO build_zones (tenant_id, legal_entity_id, project_id, code, name, kind, power_capacity_kw,
                        cooling_capacity_kw, notes)
                    VALUES (:tenant, :entity, :project, :code, :name, :kind, :power, :cooling, :notes)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", p.legalEntityId())
                    .param("project", projectId)
                    .param("code", r.code().trim().toUpperCase())
                    .param("name", r.name().trim())
                    .param("kind", r.kind() == null ? "COMMS_ROOM" : r.kind())
                    .param("power", r.powerCapacityKw())
                    .param("cooling", r.coolingCapacityKw())
                    .param("notes", Delivery.blankToNull(r.notes()))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "There is already a zone " + r.code().trim().toUpperCase());
        }
        return get(projectId);
    }

    @PutMapping("/zones/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Build updateZone(@PathVariable UUID projectId, @PathVariable UUID id, @Valid @RequestBody ZoneRequest r) {
        zoneParams(r);
        try {
            int n = jdbc.sql("""
                    UPDATE build_zones SET code = :code, name = :name, kind = coalesce(:kind, kind),
                           power_capacity_kw = :power, cooling_capacity_kw = :cooling, notes = :notes
                    WHERE id = :id AND project_id = :project
                    """)
                    .param("id", id)
                    .param("project", projectId)
                    .param("code", r.code().trim().toUpperCase())
                    .param("name", r.name().trim())
                    .param("kind", r.kind())
                    .param("power", r.powerCapacityKw())
                    .param("cooling", r.coolingCapacityKw())
                    .param("notes", Delivery.blankToNull(r.notes()))
                    .update();
            notFound(n, "Zone");
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "There is already a zone " + r.code().trim().toUpperCase());
        }
        return get(projectId);
    }

    @DeleteMapping("/zones/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Build deleteZone(@PathVariable UUID projectId, @PathVariable UUID id) {
        int racks = jdbc.sql("SELECT count(*) FROM build_racks WHERE zone_id = :id").param("id", id).query(Integer.class).single();
        if (racks > 0) {
            throw Delivery.unprocessable("Move or remove the zone's racks first");
        }
        notFound(jdbc.sql("DELETE FROM build_zones WHERE id = :id AND project_id = :project").param("id", id)
                .param("project", projectId).update(), "Zone");
        return get(projectId);
    }

    private static void zoneParams(ZoneRequest r) {
        if (r.kind() != null && !ZONE_KINDS.contains(r.kind())) {
            throw Delivery.unprocessable("Unknown zone kind " + r.kind());
        }
        nonNegative(r.powerCapacityKw(), r.coolingCapacityKw());
    }

    // ---- racks -------------------------------------------------------------------------------

    public record RackRequest(@NotNull UUID zoneId, @NotBlank String code, Integer units, BigDecimal powerBudgetKw,
            String notes) {
    }

    @PostMapping("/racks")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Build addRack(@PathVariable UUID projectId, @Valid @RequestBody RackRequest r) {
        var p = Delivery.project(jdbc, projectId);
        requireZone(projectId, r.zoneId());
        nonNegative(r.powerBudgetKw());
        try {
            jdbc.sql("""
                    INSERT INTO build_racks (tenant_id, legal_entity_id, project_id, zone_id, code, units, power_budget_kw,
                        notes)
                    VALUES (:tenant, :entity, :project, :zone, :code, :units, :power, :notes)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", p.legalEntityId())
                    .param("project", projectId)
                    .param("zone", r.zoneId())
                    .param("code", r.code().trim().toUpperCase())
                    .param("units", r.units() == null ? 42 : r.units())
                    .param("power", r.powerBudgetKw())
                    .param("notes", Delivery.blankToNull(r.notes()))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "There is already a rack " + r.code().trim().toUpperCase());
        }
        return get(projectId);
    }

    @PutMapping("/racks/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Build updateRack(@PathVariable UUID projectId, @PathVariable UUID id, @Valid @RequestBody RackRequest r) {
        requireZone(projectId, r.zoneId());
        nonNegative(r.powerBudgetKw());
        int units = r.units() == null ? 42 : r.units();
        int top = jdbc.sql("SELECT coalesce(max(position + height - 1), 0) FROM build_rack_items WHERE rack_id = :id")
                .param("id", id).query(Integer.class).single();
        if (top > units) {
            throw Delivery.unprocessable("Equipment sits up to U" + top + ", so the rack needs at least " + top + "U");
        }
        try {
            notFound(jdbc.sql("""
                    UPDATE build_racks SET zone_id = :zone, code = :code, units = :units, power_budget_kw = :power,
                           notes = :notes
                    WHERE id = :id AND project_id = :project
                    """)
                    .param("id", id)
                    .param("project", projectId)
                    .param("zone", r.zoneId())
                    .param("code", r.code().trim().toUpperCase())
                    .param("units", units)
                    .param("power", r.powerBudgetKw())
                    .param("notes", Delivery.blankToNull(r.notes()))
                    .update(), "Rack");
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "There is already a rack " + r.code().trim().toUpperCase());
        }
        return get(projectId);
    }

    @DeleteMapping("/racks/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Build deleteRack(@PathVariable UUID projectId, @PathVariable UUID id) {
        int links = jdbc.sql("SELECT count(*) FROM build_links WHERE rack_id = :id").param("id", id).query(Integer.class).single();
        if (links > 0) {
            throw Delivery.unprocessable("Links in the port schedule start in this rack; move or remove them first");
        }
        notFound(jdbc.sql("DELETE FROM build_racks WHERE id = :id AND project_id = :project").param("id", id)
                .param("project", projectId).update(), "Rack");
        return get(projectId);
    }

    // ---- rack items ----------------------------------------------------------------------

    public record RackItemRequest(@NotNull Integer position, Integer height, String kind, @NotBlank String label,
            UUID itemId, UUID serialId, Integer powerWatts, Integer ports) {
    }

    @PostMapping("/racks/{rackId}/items")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Build addItem(@PathVariable UUID projectId, @PathVariable UUID rackId, @Valid @RequestBody RackItemRequest r) {
        var p = Delivery.project(jdbc, projectId);
        fits(projectId, rackId, null, r);
        jdbc.sql("""
                INSERT INTO build_rack_items (tenant_id, legal_entity_id, rack_id, position, height, kind, label, item_id,
                    serial_id, power_watts, ports)
                VALUES (:tenant, :entity, :rack, :position, :height, :kind, :label, :item, :serial, :watts, :ports)
                """)
                .params(itemParams(r))
                .param("tenant", TenantContext.require())
                .param("entity", p.legalEntityId())
                .param("rack", rackId)
                .update();
        return get(projectId);
    }

    @PutMapping("/racks/{rackId}/items/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Build updateItem(@PathVariable UUID projectId, @PathVariable UUID rackId, @PathVariable UUID id,
            @Valid @RequestBody RackItemRequest r) {
        fits(projectId, rackId, id, r);
        notFound(jdbc.sql("""
                UPDATE build_rack_items SET position = :position, height = :height, kind = :kind, label = :label,
                       item_id = :item, serial_id = :serial, power_watts = :watts, ports = :ports
                WHERE id = :id AND rack_id = :rack
                """)
                .params(itemParams(r))
                .param("id", id)
                .param("rack", rackId)
                .update(), "Rack item");
        return get(projectId);
    }

    @DeleteMapping("/racks/{rackId}/items/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public Build deleteItem(@PathVariable UUID projectId, @PathVariable UUID rackId, @PathVariable UUID id) {
        requireRack(projectId, rackId);
        notFound(jdbc.sql("DELETE FROM build_rack_items WHERE id = :id AND rack_id = :rack").param("id", id)
                .param("rack", rackId).update(), "Rack item");
        return get(projectId);
    }

    private static Map<String, Object> itemParams(RackItemRequest r) {
        var m = new HashMap<String, Object>();
        m.put("position", r.position());
        m.put("height", r.height() == null ? 1 : r.height());
        m.put("kind", r.kind() == null ? "OTHER" : r.kind());
        m.put("label", r.label().trim());
        m.put("item", r.itemId());
        m.put("serial", r.serialId());
        m.put("watts", r.powerWatts() == null ? 0 : r.powerWatts());
        m.put("ports", r.ports());
        return m;
    }

    /** Checks the item lies inside the rack and clear of everything else in it. */
    private void fits(UUID projectId, UUID rackId, UUID itemId, RackItemRequest r) {
        int units = requireRack(projectId, rackId);
        if (r.kind() != null && !ITEM_KINDS.contains(r.kind())) {
            throw Delivery.unprocessable("Unknown equipment kind " + r.kind());
        }
        int height = r.height() == null ? 1 : r.height();
        if (r.position() < 1 || height < 1 || r.position() + height - 1 > units) {
            throw Delivery.unprocessable(r.label() + " must fit between U1 and U" + units);
        }
        if ((r.powerWatts() != null && r.powerWatts() < 0) || (r.ports() != null && r.ports() < 0)) {
            throw Delivery.unprocessable("Power and ports cannot be negative");
        }
        var clash = jdbc.sql("""
                SELECT label, position, height FROM build_rack_items
                WHERE rack_id = :rack AND (CAST(:id AS uuid) IS NULL OR id <> :id)
                  AND position <= :top AND position + height - 1 >= :bottom
                LIMIT 1
                """)
                .param("rack", rackId)
                .param("id", itemId)
                .param("top", r.position() + height - 1)
                .param("bottom", r.position())
                .query((rs, n) -> rs.getString(1) + " at U" + rs.getInt(2)
                        + (rs.getInt(3) > 1 ? "-U" + (rs.getInt(2) + rs.getInt(3) - 1) : ""))
                .optional();
        if (clash.isPresent()) {
            throw Delivery.unprocessable(r.label() + " overlaps " + clash.get());
        }
    }

    // ---- port schedule -----------------------------------------------------------------

    public record LinkRequest(@NotBlank String label, UUID rackId, String panel, String port,
            @NotBlank String toLocation, @NotBlank String media, BigDecimal lengthM, String status) {
    }

    /**
     * Adds a run of links in one go, e.g. outlets 2A-01 to 2A-48 on panel PP1 ports 1 to 48.
     * Labels and far ends are the prefix followed by the number, padded to {@code digits}.
     */
    public record LinkRange(String labelPrefix, @NotNull Integer from, @NotNull Integer to, Integer digits,
            UUID rackId, String panel, String toPrefix, @NotBlank String media, BigDecimal lengthM) {
    }

    @GetMapping("/links")
    @PreAuthorize("hasAuthority('projects.read')")
    @Transactional(readOnly = true)
    public List<Link> links(@PathVariable UUID projectId) {
        Delivery.project(jdbc, projectId);
        return jdbc.sql("""
                SELECT l.id, l.label, l.rack_id, r.code AS rack_code, l.panel, l.port, l.to_location, l.media,
                       l.length_m, l.status, l.certificate_id, c.number AS certificate_number
                FROM build_links l
                LEFT JOIN build_racks r ON r.id = l.rack_id
                LEFT JOIN test_certificates c ON c.id = l.certificate_id
                WHERE l.project_id = :id
                ORDER BY l.label
                """)
                .param("id", projectId)
                .query(Link.class)
                .list();
    }

    @PostMapping("/links")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Link> addLink(@PathVariable UUID projectId, @Valid @RequestBody LinkRequest r) {
        var p = Delivery.project(jdbc, projectId);
        insertLink(projectId, p.legalEntityId(), r);
        return links(projectId);
    }

    @PostMapping("/links/range")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Link> addRange(@PathVariable UUID projectId, @Valid @RequestBody LinkRange r) {
        var p = Delivery.project(jdbc, projectId);
        if (r.to() < r.from() || r.to() - r.from() >= 500) {
            throw Delivery.unprocessable("Choose a range of 1 to 500 links");
        }
        int digits = r.digits() == null ? Math.max(2, String.valueOf(r.to()).length()) : r.digits();
        String prefix = r.labelPrefix() == null ? "" : r.labelPrefix().trim();
        String toPrefix = r.toPrefix() == null ? prefix : r.toPrefix().trim();
        for (int i = r.from(); i <= r.to(); i++) {
            String n = String.format("%0" + digits + "d", i);
            insertLink(projectId, p.legalEntityId(), new LinkRequest(prefix + n, r.rackId(), r.panel(),
                    String.valueOf(i), toPrefix + n, r.media(), r.lengthM(), null));
        }
        return links(projectId);
    }

    @PutMapping("/links/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Link> updateLink(@PathVariable UUID projectId, @PathVariable UUID id, @Valid @RequestBody LinkRequest r) {
        linkParams(projectId, r);
        String current = jdbc.sql("SELECT status FROM build_links WHERE id = :id AND project_id = :project")
                .param("id", id).param("project", projectId).query(String.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Link not found on this project"));
        String status = r.status() == null ? current : r.status();
        if (!status.equals(current) && (status.equals("PASSED") || status.equals("FAILED"))) {
            throw Delivery.unprocessable("A link is marked passed or failed by issuing its test certificate");
        }
        try {
            jdbc.sql("""
                    UPDATE build_links SET label = :label, rack_id = :rack, panel = :panel, port = :port,
                           to_location = :to, media = :media, length_m = :length, status = :status,
                           certificate_id = CASE WHEN :status IN ('PASSED', 'FAILED') THEN certificate_id END
                    WHERE id = :id
                    """)
                    .param("id", id)
                    .param("label", r.label().trim())
                    .param("rack", r.rackId())
                    .param("panel", Delivery.blankToNull(r.panel()))
                    .param("port", Delivery.blankToNull(r.port()))
                    .param("to", r.toLocation().trim())
                    .param("media", r.media())
                    .param("length", r.lengthM())
                    .param("status", status)
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "There is already a link " + r.label().trim());
        }
        return links(projectId);
    }

    public record StatusRequest(List<UUID> ids, @NotBlank String status) {
    }

    /** Marks links installed (or back to planned) in bulk. */
    @PostMapping("/links/status")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Link> setStatus(@PathVariable UUID projectId, @Valid @RequestBody StatusRequest r) {
        if (!r.status().equals("PLANNED") && !r.status().equals("INSTALLED")) {
            throw Delivery.unprocessable("Links can be marked planned or installed here; tests mark them passed or failed");
        }
        if (r.ids() != null && !r.ids().isEmpty()) {
            jdbc.sql("""
                    UPDATE build_links SET status = :status, certificate_id = NULL
                    WHERE project_id = :project AND id IN (:ids) AND status IN ('PLANNED', 'INSTALLED')
                    """)
                    .param("status", r.status())
                    .param("project", projectId)
                    .param("ids", r.ids())
                    .update();
        }
        return links(projectId);
    }

    @DeleteMapping("/links/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Link> deleteLink(@PathVariable UUID projectId, @PathVariable UUID id) {
        int tested = jdbc.sql("SELECT count(*) FROM test_results WHERE link_id = :id").param("id", id)
                .query(Integer.class).single();
        if (tested > 0) {
            throw Delivery.unprocessable("This link is on a test certificate");
        }
        notFound(jdbc.sql("DELETE FROM build_links WHERE id = :id AND project_id = :project").param("id", id)
                .param("project", projectId).update(), "Link");
        return links(projectId);
    }

    private void insertLink(UUID projectId, UUID entityId, LinkRequest r) {
        linkParams(projectId, r);
        if (r.status() != null && !r.status().equals("PLANNED") && !r.status().equals("INSTALLED")) {
            throw Delivery.unprocessable("New links are planned or installed");
        }
        try {
            jdbc.sql("""
                    INSERT INTO build_links (tenant_id, legal_entity_id, project_id, label, rack_id, panel, port,
                        to_location, media, length_m, status)
                    VALUES (:tenant, :entity, :project, :label, :rack, :panel, :port, :to, :media, :length, :status)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("entity", entityId)
                    .param("project", projectId)
                    .param("label", r.label().trim())
                    .param("rack", r.rackId())
                    .param("panel", Delivery.blankToNull(r.panel()))
                    .param("port", Delivery.blankToNull(r.port()))
                    .param("to", r.toLocation().trim())
                    .param("media", r.media())
                    .param("length", r.lengthM())
                    .param("status", r.status() == null ? "PLANNED" : r.status())
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "There is already a link " + r.label().trim());
        }
    }

    private void linkParams(UUID projectId, LinkRequest r) {
        if (!MEDIA.contains(r.media())) {
            throw Delivery.unprocessable("Unknown cable media " + r.media());
        }
        if (r.status() != null && !LINK_STATUSES.contains(r.status())) {
            throw Delivery.unprocessable("Unknown link status " + r.status());
        }
        nonNegative(r.lengthM());
        if (r.rackId() != null) {
            requireRack(projectId, r.rackId());
        }
    }

    // ---- helpers -------------------------------------------------------------------------

    private void requireZone(UUID projectId, UUID zoneId) {
        int n = jdbc.sql("SELECT count(*) FROM build_zones WHERE id = :id AND project_id = :project")
                .param("id", zoneId).param("project", projectId).query(Integer.class).single();
        notFound(n, "Zone");
    }

    /** The rack's height in U, checking it is on the project. */
    private int requireRack(UUID projectId, UUID rackId) {
        return jdbc.sql("SELECT units FROM build_racks WHERE id = :id AND project_id = :project")
                .param("id", rackId).param("project", projectId).query(Integer.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Rack not found on this project"));
    }

    private static void notFound(int updated, String what) {
        if (updated == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, what + " not found on this project");
        }
    }

    private static void nonNegative(BigDecimal... values) {
        for (BigDecimal v : values) {
            if (v != null && v.signum() < 0) {
                throw Delivery.unprocessable("Capacities and lengths cannot be negative");
            }
        }
    }
}
