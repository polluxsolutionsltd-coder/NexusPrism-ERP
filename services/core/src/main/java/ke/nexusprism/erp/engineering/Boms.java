package ke.nexusprism.erp.engineering;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reading bills of materials: the lines of a revision, the multi-level explosion, the cost
 * of one unit rolled up from component costs, and checks that a product never ends up
 * inside itself.
 *
 * <p>A stock item costs its average cost in the company's warehouses, or its last receipt
 * price when none is in stock. A sub-assembly costs what its released revision rolls up
 * to. A component with no cost is flagged rather than counted as free.
 */
@Component
public class Boms {

    static final int MAX_DEPTH = 12;

    private final JdbcClient jdbc;

    public Boms(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Line(UUID id, int position, String type, UUID itemId, UUID componentProductId, String code,
            String name, String unit, String componentKind, UUID firmwareReleaseId, String firmwareVersion,
            String firmwareStatus, BigDecimal quantity, String reference, String notes, BigDecimal unitCost,
            BigDecimal extendedCost, String componentRevision) {
    }

    /** One row of an exploded BOM: the component, its level and the quantity per finished unit. */
    public record Node(int level, String path, String type, UUID itemId, UUID productId, String code, String name,
            String unit, BigDecimal quantityPer, BigDecimal totalPerUnit, BigDecimal unitCost, BigDecimal extendedCost,
            String revision, String firmwareVersion, String warning) {
    }

    /** A stock item needed to build units, totalled across all levels, against what is in stock. */
    public record Need(UUID itemId, String code, String name, String unit, BigDecimal perUnit, BigDecimal required,
            BigDecimal onHand, BigDecimal shortage, BigDecimal unitCost) {
    }

    public record Explosion(List<Node> nodes, List<Need> needs, BigDecimal unitCost, boolean costComplete,
            List<String> warnings) {
    }

    record RawLine(UUID id, int position, UUID itemId, UUID componentProductId, UUID firmwareReleaseId,
            BigDecimal quantity, String reference, String notes) {
    }

    record Component(UUID id, String code, String name, String unit, String kind) {
    }

    List<RawLine> rawLines(UUID revisionId) {
        return jdbc.sql("""
                SELECT id, position, item_id, component_product_id, firmware_release_id, quantity, reference, notes
                FROM bom_lines WHERE revision_id = :rev ORDER BY position
                """).param("rev", revisionId).query(RawLine.class).list();
    }

    Optional<UUID> releasedRevision(UUID productId) {
        return jdbc.sql("SELECT id FROM bom_revisions WHERE product_id = :p AND status = 'RELEASED'")
                .param("p", productId).query(UUID.class).optional();
    }

    private String revisionLabel(UUID revisionId) {
        return jdbc.sql("SELECT revision FROM bom_revisions WHERE id = :id").param("id", revisionId)
                .query(String.class).single();
    }

    /** Average cost in the company's warehouses, else the last price it was received at. */
    BigDecimal itemCost(UUID entityId, UUID itemId) {
        BigDecimal avg = jdbc.sql("""
                SELECT CASE WHEN sum(quantity) > 0 THEN sum(value) / sum(quantity) END
                FROM stock_balances WHERE legal_entity_id = :entity AND item_id = :item
                """).param("entity", entityId).param("item", itemId).query(BigDecimal.class).optional().orElse(null);
        if (avg != null) {
            return avg.setScale(4, RoundingMode.HALF_UP);
        }
        return jdbc.sql("""
                SELECT l.unit_cost FROM goods_receipt_lines l JOIN goods_receipts r ON r.id = l.goods_receipt_id
                WHERE r.legal_entity_id = :entity AND l.item_id = :item
                ORDER BY r.receipt_date DESC, r.created_at DESC LIMIT 1
                """).param("entity", entityId).param("item", itemId).query(BigDecimal.class).optional().orElse(null);
    }

    private Component item(UUID id) {
        return jdbc.sql("SELECT id, code, name, unit, kind FROM items WHERE id = :id").param("id", id)
                .query(Component.class).single();
    }

    private Component product(UUID id) {
        return jdbc.sql("SELECT id, code, name, 'pcs' AS unit, kind FROM products WHERE id = :id").param("id", id)
                .query(Component.class).single();
    }

    private record Firmware(String version, String status) {
    }

    private Firmware firmware(UUID id) {
        return id == null ? null : jdbc.sql("SELECT version, status FROM firmware_releases WHERE id = :id")
                .param("id", id).query(Firmware.class).single();
    }

    /** The lines of one revision with their costs, one level only. */
    public List<Line> lines(UUID entityId, UUID revisionId) {
        List<Line> out = new ArrayList<>();
        for (RawLine l : rawLines(revisionId)) {
            Firmware fw = firmware(l.firmwareReleaseId());
            if (l.itemId() != null) {
                Component c = item(l.itemId());
                BigDecimal cost = itemCost(entityId, l.itemId());
                out.add(new Line(l.id(), l.position(), "ITEM", l.itemId(), null, c.code(), c.name(), c.unit(), c.kind(),
                        null, null, null, l.quantity(), l.reference(), l.notes(), cost, times(cost, l.quantity()), null));
            } else {
                Component c = product(l.componentProductId());
                Optional<UUID> rel = releasedRevision(l.componentProductId());
                BigDecimal cost;
                if (rel.isPresent()) {
                    Explosion x = explode(entityId, rel.get(), BigDecimal.ONE);
                    cost = x.costComplete() ? x.unitCost() : null;
                } else {
                    cost = bomless(c) ? BigDecimal.ZERO : null;
                }
                out.add(new Line(l.id(), l.position(), "PRODUCT", null, l.componentProductId(), c.code(), c.name(),
                        c.unit(), c.kind(), l.firmwareReleaseId(), fw == null ? null : fw.version(),
                        fw == null ? null : fw.status(), l.quantity(), l.reference(), l.notes(), cost,
                        times(cost, l.quantity()), rel.map(this::revisionLabel).orElse(null)));
            }
        }
        return out;
    }

    /** Every component at every level for {@code quantity} finished units, with stock needs. */
    public Explosion explode(UUID entityId, UUID revisionId, BigDecimal quantity) {
        List<Node> nodes = new ArrayList<>();
        Map<UUID, BigDecimal> perUnit = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        UUID productId = jdbc.sql("SELECT product_id FROM bom_revisions WHERE id = :id").param("id", revisionId)
                .query(UUID.class).single();
        Set<UUID> path = new HashSet<>();
        path.add(productId);
        boolean[] complete = {true};
        BigDecimal cost = walk(entityId, revisionId, 1, "", BigDecimal.ONE, path, nodes, perUnit, warnings, complete);
        List<Need> needs = new ArrayList<>();
        for (var e : perUnit.entrySet()) {
            Component c = item(e.getKey());
            if (!"STOCK".equals(c.kind())) {
                continue;
            }
            BigDecimal required = e.getValue().multiply(quantity);
            BigDecimal onHand = jdbc.sql("""
                    SELECT coalesce(sum(quantity), 0) FROM stock_balances WHERE legal_entity_id = :entity AND item_id = :item
                    """).param("entity", entityId).param("item", e.getKey()).query(BigDecimal.class).single();
            BigDecimal shortage = required.subtract(onHand).max(BigDecimal.ZERO);
            needs.add(new Need(e.getKey(), c.code(), c.name(), c.unit(), e.getValue(), required, onHand, shortage,
                    itemCost(entityId, e.getKey())));
        }
        return new Explosion(nodes, needs, cost.setScale(2, RoundingMode.HALF_UP), complete[0], warnings);
    }

    private BigDecimal walk(UUID entityId, UUID revisionId, int level, String prefix, BigDecimal multiplier,
            Set<UUID> path, List<Node> nodes, Map<UUID, BigDecimal> perUnit, List<String> warnings, boolean[] complete) {
        BigDecimal total = BigDecimal.ZERO;
        for (RawLine l : rawLines(revisionId)) {
            String p = prefix.isEmpty() ? String.valueOf(l.position()) : prefix + "." + l.position();
            BigDecimal totalPer = l.quantity().multiply(multiplier);
            if (l.itemId() != null) {
                Component c = item(l.itemId());
                BigDecimal cost = itemCost(entityId, l.itemId());
                String warning = null;
                if (cost == null) {
                    complete[0] = false;
                    warning = "No cost: never received into this company";
                } else {
                    total = total.add(cost.multiply(l.quantity()));
                }
                perUnit.merge(l.itemId(), totalPer, BigDecimal::add);
                nodes.add(new Node(level, p, "ITEM", l.itemId(), null, c.code(), c.name(), c.unit(), l.quantity(),
                        totalPer, cost, times(cost, l.quantity()), null, null, warning));
                continue;
            }
            Component c = product(l.componentProductId());
            Firmware fw = firmware(l.firmwareReleaseId());
            Optional<UUID> rel = releasedRevision(l.componentProductId());
            String warning = null;
            if (fw != null && "WITHDRAWN".equals(fw.status())) {
                warning = "Firmware " + fw.version() + " has been withdrawn";
                warnings.add(c.code() + ": " + warning);
            } else if (fw != null && "DRAFT".equals(fw.status())) {
                warning = "Firmware " + fw.version() + " is not released yet";
                warnings.add(c.code() + ": " + warning);
            }
            if (path.contains(l.componentProductId())) {
                warnings.add(c.code() + " contains itself");
                nodes.add(new Node(level, p, "PRODUCT", null, c.id(), c.code(), c.name(), c.unit(), l.quantity(),
                        totalPer, null, null, null, fw == null ? null : fw.version(), "Contains itself"));
                complete[0] = false;
                continue;
            }
            if (rel.isEmpty() || level >= MAX_DEPTH) {
                boolean bomless = bomless(c);
                if (!bomless) {
                    complete[0] = false;
                    warning = warning != null ? warning : "No released BOM, so no cost";
                }
                nodes.add(new Node(level, p, "PRODUCT", null, c.id(), c.code(), c.name(), c.unit(), l.quantity(),
                        totalPer, bomless ? BigDecimal.ZERO : null, bomless ? BigDecimal.ZERO : null, null,
                        fw == null ? null : fw.version(), warning));
                continue;
            }
            int at = nodes.size();
            path.add(c.id());
            BigDecimal sub = walk(entityId, rel.get(), level + 1, p, totalPer, path, nodes, perUnit, warnings, complete);
            path.remove(c.id());
            BigDecimal ext = sub.multiply(l.quantity());
            total = total.add(ext);
            nodes.add(at, new Node(level, p, "PRODUCT", null, c.id(), c.code(), c.name(), c.unit(), l.quantity(),
                    totalPer, sub.setScale(2, RoundingMode.HALF_UP), ext.setScale(2, RoundingMode.HALF_UP),
                    revisionLabel(rel.get()), fw == null ? null : fw.version(), warning));
        }
        return total;
    }

    /**
     * Fails if putting {@code componentId} into {@code productId}'s BOM would make the product
     * contain itself, directly or through the component's released sub-assemblies.
     */
    void requireNoCycle(UUID productId, UUID componentId) {
        if (productId.equals(componentId)) {
            throw Eng.unprocessable("A product cannot be part of its own BOM");
        }
        Set<UUID> seen = new HashSet<>();
        List<UUID> todo = new ArrayList<>(List.of(componentId));
        while (!todo.isEmpty()) {
            UUID p = todo.removeLast();
            if (!seen.add(p)) {
                continue;
            }
            Optional<UUID> rel = releasedRevision(p);
            if (rel.isEmpty()) {
                continue;
            }
            for (RawLine l : rawLines(rel.get())) {
                if (l.componentProductId() == null) {
                    continue;
                }
                if (l.componentProductId().equals(productId)) {
                    String code = product(componentId).code();
                    throw Eng.unprocessable(code + " already contains this product, so it cannot also be part of it");
                }
                todo.add(l.componentProductId());
            }
        }
    }

    /** Firmware and software have no parts of their own to cost. */
    private static boolean bomless(Component c) {
        return "FIRMWARE".equals(c.kind()) || "SOFTWARE".equals(c.kind());
    }

    private static BigDecimal times(BigDecimal cost, BigDecimal qty) {
        return cost == null ? null : cost.multiply(qty).setScale(2, RoundingMode.HALF_UP);
    }
}
