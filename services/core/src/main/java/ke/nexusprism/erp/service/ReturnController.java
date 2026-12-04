package ke.nexusprism.erp.service;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.time.OffsetDateTime;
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
 * Returns (RMA): faulty units taken back from customers, sent to the supplier, repaired,
 * replaced or rejected, and given back. While a unit is away its asset shows as under repair.
 */
@RestController
@RequestMapping("/api/v1/service/returns")
public class ReturnController {

    static final List<String> OPEN = List.of("RECEIVED", "AT_SUPPLIER", "REPAIRED", "REPLACED", "REJECTED");

    /** Where each status may move to. */
    private static final Map<String, List<String>> MOVES = Map.of(
            "RECEIVED", List.of("AT_SUPPLIER", "REPAIRED", "REPLACED", "REJECTED"),
            "AT_SUPPLIER", List.of("REPAIRED", "REPLACED", "REJECTED"),
            "REPAIRED", List.of("RETURNED"),
            "REPLACED", List.of("RETURNED"),
            "REJECTED", List.of("RETURNED", "CLOSED"),
            "RETURNED", List.of("CLOSED"),
            "CLOSED", List.of());

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final SequenceService sequences;
    private final AuditService audit;

    public ReturnController(JdbcClient jdbc, LegalEntityRepository entities, SequenceService sequences,
            AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.sequences = sequences;
        this.audit = audit;
    }

    public record Return(UUID id, UUID legalEntityId, String number, UUID customerId, String customerName,
            UUID assetId, String assetNumber, String assetName, UUID ticketId, String ticketNumber, String item,
            String serial, String fault, boolean underWarranty, UUID supplierId, String supplierName,
            String supplierRef, String waybill, String status, LocalDate receivedOn, LocalDate sentOn,
            LocalDate outcomeOn, String replacementSerial, LocalDate returnedOn, String notes, int daysOpen) {
    }

    public record Event(long id, String fromStatus, String toStatus, String note, String createdByName,
            OffsetDateTime createdAt) {
    }

    public record ReturnDetail(Return ret, List<Event> events) {
    }

    public record ReturnRequest(@NotNull UUID entityId, @NotNull UUID customerId, UUID assetId, UUID ticketId,
            String item, String serial, @NotBlank String fault, Boolean underWarranty, UUID supplierId,
            String supplierRef, String waybill, LocalDate receivedOn, String replacementSerial, String notes) {
    }

    public record StatusRequest(@NotBlank String status, LocalDate date, String note, UUID supplierId,
            String supplierRef, String waybill, String replacementSerial) {
    }

    private static final String SELECT_SQL = """
            SELECT r.id, r.legal_entity_id, r.number, r.customer_id, cu.name AS customer_name, r.asset_id,
                   a.number AS asset_number, a.name AS asset_name, r.ticket_id, t.number AS ticket_number, r.item,
                   r.serial, r.fault, r.under_warranty, r.supplier_id, s.name AS supplier_name, r.supplier_ref,
                   r.waybill, r.status, r.received_on, r.sent_on, r.outcome_on, r.replacement_serial, r.returned_on,
                   r.notes, (coalesce(r.returned_on, current_date) - r.received_on) AS days_open
            FROM service_returns r
            JOIN customers cu ON cu.id = r.customer_id
            LEFT JOIN service_assets a ON a.id = r.asset_id
            LEFT JOIN service_tickets t ON t.id = r.ticket_id
            LEFT JOIN suppliers s ON s.id = r.supplier_id
            """;

    /** {@code view}: OPEN (default: not yet given back), ALL. */
    @GetMapping
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<Return> list(@RequestParam UUID entityId, @RequestParam(required = false) String view,
            @RequestParam(required = false) UUID customerId, @RequestParam(required = false) UUID assetId) {
        entities.require(entityId);
        return jdbc.sql(SELECT_SQL + """
                WHERE r.legal_entity_id = :entity
                  AND (:all OR r.status IN ('RECEIVED', 'AT_SUPPLIER', 'REPAIRED', 'REPLACED', 'REJECTED'))
                  AND (CAST(:customer AS uuid) IS NULL OR r.customer_id = :customer)
                  AND (CAST(:asset AS uuid) IS NULL OR r.asset_id = :asset)
                ORDER BY r.received_on DESC, r.number DESC
                LIMIT 1000
                """)
                .param("entity", entityId)
                .param("all", "ALL".equalsIgnoreCase(view) || assetId != null)
                .param("customer", customerId)
                .param("asset", assetId)
                .query(Return.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public ReturnDetail get(@PathVariable UUID id) {
        Return r = find(id);
        List<Event> events = jdbc.sql("""
                SELECT e.id, e.from_status, e.to_status, e.note, u.full_name AS created_by_name, e.created_at
                FROM service_return_events e LEFT JOIN users u ON u.id = e.created_by
                WHERE e.return_id = :id ORDER BY e.id
                """)
                .param("id", id)
                .query(Event.class)
                .list();
        return new ReturnDetail(r, events);
    }

    Return find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE r.id = :id").param("id", id).query(Return.class).optional()
                .orElseThrow(() -> Svc.notFound("Return"));
    }

    /**
     * Books in a faulty unit. With an asset, the item and serial default to the asset's, the
     * warranty flag to whether the asset is under warranty, and the asset is marked under repair.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public ReturnDetail create(@Valid @RequestBody ReturnRequest r) {
        entities.require(r.entityId());
        Svc.requireCustomer(jdbc, r.customerId());
        String item = Svc.blankToNull(r.item());
        String serial = Svc.blankToNull(r.serial());
        Boolean warranty = r.underWarranty();
        if (r.assetId() != null) {
            var a = asset(r.entityId(), r.customerId(), r.assetId());
            item = item == null ? a.name() : item;
            serial = serial == null ? a.serial() : serial;
            warranty = warranty == null ? a.underWarranty() : warranty;
        }
        if (item == null) {
            throw Svc.unprocessable("Say what the unit is, or choose the asset");
        }
        validateLinks(r);
        LocalDate received = r.receivedOn() == null ? LocalDate.now() : r.receivedOn();
        if (received.isAfter(LocalDate.now())) {
            throw Svc.unprocessable("The unit cannot be received in the future");
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO service_returns (id, tenant_id, legal_entity_id, number, customer_id, asset_id, ticket_id,
                    item, serial, fault, under_warranty, supplier_id, supplier_ref, waybill, received_on, notes,
                    created_by)
                VALUES (:id, :tenant, :entity, :number, :customer, :asset, :ticket, :item, :serial, :fault, :warranty,
                    :supplier, :supplierRef, :waybill, :received, :notes, :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", r.entityId())
                .param("number", sequences.next(r.entityId(), "RMA"))
                .param("customer", r.customerId())
                .param("asset", r.assetId())
                .param("ticket", r.ticketId())
                .param("item", item)
                .param("serial", serial)
                .param("fault", r.fault().trim())
                .param("warranty", Boolean.TRUE.equals(warranty))
                .param("supplier", r.supplierId())
                .param("supplierRef", Svc.blankToNull(r.supplierRef()))
                .param("waybill", Svc.blankToNull(r.waybill()))
                .param("received", received)
                .param("notes", Svc.blankToNull(r.notes()))
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
        if (r.assetId() != null) {
            jdbc.sql("UPDATE service_assets SET status = 'UNDER_REPAIR' WHERE id = :id AND status = 'ACTIVE'")
                    .param("id", r.assetId()).update();
        }
        event(r.entityId(), id, null, "RECEIVED", "Received from the customer");
        audit.record(AuthenticatedUser.userId(), "RETURN_RECEIVED", "service_return", id,
                Map.of("number", find(id).number()));
        return get(id);
    }

    /** Corrects the details. The customer and asset stay as booked in. */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public ReturnDetail update(@PathVariable UUID id, @Valid @RequestBody ReturnRequest r) {
        Return cur = lock(id);
        if (!cur.customerId().equals(r.customerId()) || !java.util.Objects.equals(cur.assetId(), r.assetId())) {
            throw Svc.unprocessable("The customer and asset of a return cannot change");
        }
        validateLinks(r);
        jdbc.sql("""
                UPDATE service_returns SET ticket_id = :ticket, item = coalesce(:item, item), serial = :serial,
                       fault = :fault, under_warranty = :warranty, supplier_id = :supplier,
                       supplier_ref = :supplierRef, waybill = :waybill, received_on = coalesce(:received, received_on),
                       replacement_serial = :replacement, notes = :notes
                WHERE id = :id
                """)
                .param("ticket", r.ticketId())
                .param("item", Svc.blankToNull(r.item()))
                .param("serial", Svc.blankToNull(r.serial()))
                .param("fault", r.fault().trim())
                .param("warranty", Boolean.TRUE.equals(r.underWarranty()))
                .param("supplier", r.supplierId())
                .param("supplierRef", Svc.blankToNull(r.supplierRef()))
                .param("waybill", Svc.blankToNull(r.waybill()))
                .param("received", r.receivedOn())
                .param("replacement", Svc.blankToNull(r.replacementSerial()))
                .param("notes", Svc.blankToNull(r.notes()))
                .param("id", id)
                .update();
        return get(id);
    }

    /**
     * Moves a return on: sent to the supplier (needs the supplier), repaired, replaced (needs the
     * new serial), rejected, given back to the customer, or closed. Giving it back puts the asset
     * back in service, with the replacement's serial if the unit was replaced.
     */
    @PostMapping("/{id}/status")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public ReturnDetail status(@PathVariable UUID id, @Valid @RequestBody StatusRequest r) {
        Return cur = lock(id);
        String to = r.status();
        if (!MOVES.getOrDefault(cur.status(), List.of()).contains(to)) {
            throw Svc.unprocessable("A return that is " + words(cur.status()) + " cannot be marked " + words(to));
        }
        LocalDate date = r.date() == null ? LocalDate.now() : r.date();
        if (date.isAfter(LocalDate.now())) {
            throw Svc.unprocessable("The date cannot be in the future");
        }
        UUID supplier = r.supplierId() != null ? r.supplierId() : cur.supplierId();
        if (to.equals("AT_SUPPLIER") && supplier == null) {
            throw Svc.unprocessable("Choose the supplier it is going to");
        }
        String replacement = Svc.blankToNull(r.replacementSerial()) != null ? r.replacementSerial().trim()
                : cur.replacementSerial();
        if (to.equals("REPLACED") && replacement == null) {
            throw Svc.unprocessable("Give the replacement unit's serial number");
        }
        jdbc.sql("""
                UPDATE service_returns SET status = :to, supplier_id = :supplier,
                       supplier_ref = coalesce(:supplierRef, supplier_ref), waybill = coalesce(:waybill, waybill),
                       replacement_serial = :replacement,
                       sent_on = CASE WHEN :to = 'AT_SUPPLIER' THEN :date ELSE sent_on END,
                       outcome_on = CASE WHEN :to IN ('REPAIRED', 'REPLACED', 'REJECTED') THEN :date ELSE outcome_on END,
                       returned_on = CASE WHEN :to = 'RETURNED' THEN :date ELSE returned_on END
                WHERE id = :id
                """)
                .param("to", to)
                .param("supplier", supplier)
                .param("supplierRef", Svc.blankToNull(r.supplierRef()))
                .param("waybill", Svc.blankToNull(r.waybill()))
                .param("replacement", replacement)
                .param("date", date)
                .param("id", id)
                .update();
        if (to.equals("RETURNED") && cur.assetId() != null) {
            boolean replaced = cur.status().equals("REPLACED");
            jdbc.sql("""
                    UPDATE service_assets SET status = CASE WHEN status = 'UNDER_REPAIR' THEN 'ACTIVE' ELSE status END,
                           serial = CASE WHEN :replaced THEN :serial ELSE serial END,
                           notes = CASE WHEN :replaced THEN concat_ws(E'\\n', notes, :note) ELSE notes END
                    WHERE id = :asset
                    """)
                    .param("replaced", replaced)
                    .param("serial", replacement)
                    .param("note", "Unit replaced under " + cur.number() + " on " + date + " (was serial "
                            + (cur.serial() == null ? "not recorded" : cur.serial()) + ")")
                    .param("asset", cur.assetId())
                    .update();
        }
        event(cur.legalEntityId(), id, cur.status(), to, Svc.blankToNull(r.note()));
        audit.record(AuthenticatedUser.userId(), "RETURN_" + to, "service_return", id, Map.of("number", cur.number()));
        return get(id);
    }

    // ---- helpers ---------------------------------------------------------------------------

    record AssetRef(String name, String serial, boolean underWarranty) {
    }

    private AssetRef asset(UUID entityId, UUID customerId, UUID assetId) {
        var a = jdbc.sql("""
                SELECT name, serial, coalesce(warranty_until >= current_date, false) AS under_warranty, customer_id,
                       legal_entity_id
                FROM service_assets WHERE id = :id
                """)
                .param("id", assetId)
                .query((rs, n) -> new Object[] {new AssetRef(rs.getString(1), rs.getString(2), rs.getBoolean(3)),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class)})
                .optional()
                .orElseThrow(() -> Svc.unprocessable("Unknown asset"));
        if (!a[1].equals(customerId) || !a[2].equals(entityId)) {
            throw Svc.unprocessable("That asset belongs to another customer or company");
        }
        return (AssetRef) a[0];
    }

    private void validateLinks(ReturnRequest r) {
        if (r.ticketId() != null) {
            boolean ok = jdbc.sql("""
                    SELECT count(*) > 0 FROM service_tickets
                    WHERE id = :id AND customer_id = :c AND legal_entity_id = :e
                    """).param("id", r.ticketId()).param("c", r.customerId()).param("e", r.entityId())
                    .query(Boolean.class).single();
            if (!ok) {
                throw Svc.unprocessable("That ticket is for another customer or company");
            }
        }
        if (r.supplierId() != null) {
            boolean ok = jdbc.sql("SELECT count(*) > 0 FROM suppliers WHERE id = :id").param("id", r.supplierId())
                    .query(Boolean.class).single();
            if (!ok) {
                throw Svc.unprocessable("Unknown supplier");
            }
        }
    }

    private Return lock(UUID id) {
        jdbc.sql("SELECT id FROM service_returns WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class)
                .optional().orElseThrow(() -> Svc.notFound("Return"));
        return find(id);
    }

    private void event(UUID entityId, UUID returnId, String from, String to, String note) {
        jdbc.sql("""
                INSERT INTO service_return_events (tenant_id, legal_entity_id, return_id, from_status, to_status, note,
                    created_by)
                VALUES (:tenant, :entity, :ret, :from, :to, :note, :user)
                """)
                .param("tenant", TenantContext.require())
                .param("entity", entityId)
                .param("ret", returnId)
                .param("from", from)
                .param("to", to)
                .param("note", note)
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
    }

    private static String words(String status) {
        return switch (status) {
            case "AT_SUPPLIER" -> "at the supplier";
            case "RETURNED" -> "returned to the customer";
            default -> status.toLowerCase();
        };
    }
}
