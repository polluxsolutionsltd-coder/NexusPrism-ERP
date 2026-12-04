package ke.nexusprism.erp.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.projects.ProjectLinks;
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

/** Items (shared by the group) and each company's warehouses, sites and vans. */
@RestController
@RequestMapping("/api/v1/inventory")
public class MasterDataController {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AuditService audit;

    public MasterDataController(JdbcClient jdbc, LegalEntityRepository entities, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.audit = audit;
    }

    // ------------------------------------------------------------------------------------
    // Items
    // ------------------------------------------------------------------------------------

    public record Item(UUID id, String code, String name, String description, String kind, String tracking,
            String unit, String category, String taxCode, BigDecimal salePrice, BigDecimal reelLength,
            BigDecimal reorderLevel, UUID businessLineId, boolean isActive, BigDecimal onHand, BigDecimal value) {
    }

    public record ItemRequest(@NotBlank String code, @NotBlank String name, String description, String kind,
            String tracking, String unit, String category, String taxCode, BigDecimal salePrice,
            BigDecimal reelLength, BigDecimal reorderLevel, UUID businessLineId, Boolean isActive) {
    }

    static final String ITEM_COLUMNS = """
            i.id, i.code, i.name, i.description, i.kind, i.tracking, i.unit, i.category, i.tax_code, i.sale_price,
            i.reel_length, i.reorder_level, i.business_line_id, i.is_active""";

    /** Items, with what the given company holds of each when {@code entityId} is passed. */
    @GetMapping("/items")
    @PreAuthorize("hasAuthority('inventory.read') or hasAuthority('sales.read') or hasAuthority('purchasing.read')"
            + " or hasAuthority('engineering.read')")
    @Transactional(readOnly = true)
    public List<Item> items(@RequestParam(required = false) UUID entityId) {
        return jdbc.sql("SELECT " + ITEM_COLUMNS + """
                       , coalesce(b.quantity, 0) AS on_hand, coalesce(b.value, 0) AS value
                FROM items i
                LEFT JOIN (SELECT item_id, sum(quantity) AS quantity, sum(value) AS value FROM stock_balances
                           WHERE legal_entity_id = :entity GROUP BY item_id) b ON b.item_id = i.id
                ORDER BY i.code
                """)
                .param("entity", entityId)
                .query(Item.class)
                .list();
    }

    @PostMapping("/items")
    @PreAuthorize("hasAuthority('inventory.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Item createItem(@Valid @RequestBody ItemRequest r) {
        var v = validate(r);
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    INSERT INTO items (id, tenant_id, code, name, description, kind, tracking, unit, category, tax_code,
                        sale_price, reel_length, reorder_level, business_line_id)
                    VALUES (:id, :tenant, :code, :name, :description, :kind, :tracking, :unit, :category, :tax,
                        :price, :reel, :reorder, :line)
                    """)
                    .param("id", id)
                    .param("tenant", TenantContext.require())
                    .param("code", v.code())
                    .params(itemParams(r, v))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "An item with code " + v.code() + " already exists");
        }
        audit.record(AuthenticatedUser.userId(), "ITEM_CREATED", "item", id, Map.of("code", v.code()));
        return item(id);
    }

    @PutMapping("/items/{id}")
    @PreAuthorize("hasAuthority('inventory.manage')")
    @Transactional
    public Item updateItem(@PathVariable UUID id, @Valid @RequestBody ItemRequest r) {
        var current = item(id);
        var v = validate(r);
        boolean moved = jdbc.sql("SELECT count(*) > 0 FROM stock_moves WHERE item_id = :id")
                .param("id", id).query(Boolean.class).single();
        if (moved && (!current.kind().equals(v.kind()) || !current.tracking().equals(v.tracking())
                || !current.unit().equals(v.unit()))) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Stock of " + current.code() + " has moved, so its kind, tracking and unit can no longer change");
        }
        jdbc.sql("""
                UPDATE items SET code = :code, name = :name, description = :description, kind = :kind,
                       tracking = :tracking, unit = :unit, category = :category, tax_code = :tax, sale_price = :price,
                       reel_length = :reel, reorder_level = :reorder, business_line_id = :line, is_active = :active
                WHERE id = :id
                """)
                .param("id", id)
                .param("code", v.code())
                .param("active", r.isActive() == null || r.isActive())
                .params(itemParams(r, v))
                .update();
        return item(id);
    }

    private record ValidItem(String code, String kind, String tracking, String unit, String taxCode) {
    }

    private static ValidItem validate(ItemRequest r) {
        String code = r.code().trim().toUpperCase();
        String kind = r.kind() == null ? "STOCK" : r.kind();
        String tracking = r.tracking() == null || kind.equals("SERVICE") ? "NONE" : r.tracking();
        if (!List.of("STOCK", "SERVICE").contains(kind) || !List.of("NONE", "SERIAL", "REEL").contains(tracking)) {
            throw unprocessable("Unknown item kind or tracking");
        }
        String unit = r.unit() == null || r.unit().isBlank() ? (tracking.equals("REEL") ? "m" : "pcs") : r.unit().trim();
        String tax = r.taxCode() == null ? "B" : r.taxCode();
        return new ValidItem(code, kind, tracking, unit, tax);
    }

    private static Map<String, Object> itemParams(ItemRequest r, ValidItem v) {
        var m = new java.util.HashMap<String, Object>();
        m.put("name", r.name().trim());
        m.put("description", r.description());
        m.put("kind", v.kind());
        m.put("tracking", v.tracking());
        m.put("unit", v.unit());
        m.put("category", r.category() == null || r.category().isBlank() ? null : r.category().trim());
        m.put("tax", v.taxCode());
        m.put("price", r.salePrice());
        m.put("reel", v.tracking().equals("REEL") ? r.reelLength() : null);
        m.put("reorder", r.reorderLevel());
        m.put("line", r.businessLineId());
        return m;
    }

    Item item(UUID id) {
        return jdbc.sql("SELECT " + ITEM_COLUMNS + ", 0 AS on_hand, 0 AS value FROM items i WHERE i.id = :id")
                .param("id", id)
                .query(Item.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Item not found"));
    }

    // ------------------------------------------------------------------------------------
    // Warehouses
    // ------------------------------------------------------------------------------------

    public record Warehouse(UUID id, UUID legalEntityId, String code, String name, String kind, UUID projectId,
            String projectNumber, String custodian, boolean isActive, BigDecimal value) {
    }

    public record WarehouseRequest(@NotNull UUID entityId, @NotBlank String code, @NotBlank String name,
            String kind, UUID projectId, String custodian, Boolean isActive) {
    }

    @GetMapping("/warehouses")
    @PreAuthorize("hasAuthority('inventory.read')")
    @Transactional(readOnly = true)
    public List<Warehouse> warehouses(@RequestParam UUID entityId) {
        return jdbc.sql("""
                SELECT w.id, w.legal_entity_id, w.code, w.name, w.kind, w.project_id, p.number AS project_number,
                       w.custodian, w.is_active,
                       coalesce((SELECT sum(b.value) FROM stock_balances b WHERE b.warehouse_id = w.id), 0) AS value
                FROM warehouses w LEFT JOIN projects p ON p.id = w.project_id
                WHERE w.legal_entity_id = :entity
                ORDER BY w.kind, w.code
                """)
                .param("entity", entityId)
                .query(Warehouse.class)
                .list();
    }

    @PostMapping("/warehouses")
    @PreAuthorize("hasAuthority('inventory.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, UUID> createWarehouse(@Valid @RequestBody WarehouseRequest r) {
        entities.require(r.entityId());
        UUID id = UUID.randomUUID();
        String code = r.code().trim().toUpperCase();
        try {
            jdbc.sql("""
                    INSERT INTO warehouses (id, tenant_id, legal_entity_id, code, name, kind, project_id, custodian)
                    VALUES (:id, :tenant, :entity, :code, :name, :kind, :project, :custodian)
                    """)
                    .param("id", id)
                    .param("tenant", TenantContext.require())
                    .param("entity", r.entityId())
                    .param("code", code)
                    .param("name", r.name().trim())
                    .param("kind", r.kind() == null ? "STORE" : r.kind())
                    .param("project", ProjectLinks.requireOpen(jdbc, r.entityId(), r.projectId()))
                    .param("custodian", r.custodian())
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "A warehouse with code " + code + " already exists");
        }
        audit.record(AuthenticatedUser.userId(), "WAREHOUSE_CREATED", "warehouse", id, Map.of("code", code));
        return Map.of("id", id);
    }

    @PutMapping("/warehouses/{id}")
    @PreAuthorize("hasAuthority('inventory.manage')")
    @Transactional
    public void updateWarehouse(@PathVariable UUID id, @Valid @RequestBody WarehouseRequest r) {
        boolean active = r.isActive() == null || r.isActive();
        if (!active) {
            boolean holds = jdbc.sql("SELECT count(*) > 0 FROM stock_balances WHERE warehouse_id = :id AND quantity > 0")
                    .param("id", id).query(Boolean.class).single();
            if (holds) {
                throw new ApiException(HttpStatus.CONFLICT, "Move the stock out of this warehouse before closing it");
            }
        }
        int n = jdbc.sql("""
                UPDATE warehouses SET name = :name, kind = :kind, project_id = :project, custodian = :custodian,
                       is_active = :active
                WHERE id = :id AND legal_entity_id = :entity
                """)
                .param("id", id)
                .param("entity", r.entityId())
                .param("name", r.name().trim())
                .param("kind", r.kind() == null ? "STORE" : r.kind())
                .param("project", ProjectLinks.requireOpen(jdbc, r.entityId(), r.projectId()))
                .param("custodian", r.custodian())
                .param("active", active)
                .update();
        if (n == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Warehouse not found");
        }
    }

    private static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
