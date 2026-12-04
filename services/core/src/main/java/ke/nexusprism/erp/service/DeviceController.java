package ke.nexusprism.erp.service;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.security.IntegrationKeyFilter;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Device health and usage from the product platforms. A platform posts events with an
 * integration key; each is matched to an installed asset by its device id. A fault opens a
 * helpdesk ticket (or adds to the one already open for that unit), a recovery notes it, and
 * usage counts bill metered service contracts.
 */
@RestController
public class DeviceController {

    static final int MAX_EVENTS = 500;
    static final List<String> KINDS = List.of("HEARTBEAT", "HEALTH", "FAULT", "RECOVERY", "USAGE");
    static final List<String> SEVERITIES = List.of("INFO", "WARNING", "CRITICAL");
    private static final String DEVICE_ID = "^[A-Za-z0-9][A-Za-z0-9:._/-]{0,79}$";
    private static final String METRIC = "^[a-z0-9_.-]{1,40}$";
    private static final String OPEN_MONITORING_TICKET = """
            SELECT id FROM service_tickets
            WHERE asset_id = :asset AND channel = 'MONITORING' AND status IN ('NEW', 'IN_PROGRESS', 'WAITING')
            ORDER BY opened_at DESC LIMIT 1
            """;

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final TicketController tickets;
    private final AuditService audit;
    private final TransactionTemplate tx;

    public DeviceController(JdbcClient jdbc, LegalEntityRepository entities, TicketController tickets,
            AuditService audit, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.tickets = tickets;
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ---- ingest ----------------------------------------------------------------------------

    /**
     * One event from a device. externalId is the platform's own id for it, so an event sent twice
     * is kept once. Usage events carry a metric (what is counted) and the count since the last one.
     */
    public record Event(String externalId, String deviceId, String kind, String severity, String code,
            String message, String metric, BigDecimal value, OffsetDateTime occurredAt) {
    }

    public record IngestRequest(@NotNull @Size(max = MAX_EVENTS) List<Event> events) {
    }

    /** ACCEPTED, DUPLICATE (kept before), UNKNOWN_DEVICE (kept, no asset has the device id yet) or REJECTED. */
    public record Outcome(int index, String externalId, String outcome, String message, String ticketNumber) {
    }

    public record IngestResult(int accepted, int duplicates, int unknownDevices, int rejected,
            List<Outcome> outcomes) {
    }

    private record Unit(UUID id, String number, String name, UUID customerId, String status) {
    }

    @PostMapping("/api/v1/ingest/events")
    @PreAuthorize("hasAuthority('" + IntegrationKeyFilter.AUTHORITY + "')")
    public IngestResult ingest(@Valid @RequestBody IngestRequest r) {
        var key = (IntegrationKeyFilter.Principal) SecurityContextHolder.getContext().getAuthentication()
                .getPrincipal();
        List<Event> events = r.events();
        Outcome[] outcomes = new Outcome[events.size()];
        // In the order they happened, so a fault and its recovery in one batch end in the right state.
        List<Integer> order = IntStream.range(0, events.size()).boxed()
                .sorted(Comparator.comparing(i -> events.get(i).occurredAt(),
                        Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();
        for (int i : order) {
            Event e = events.get(i);
            String problem = problem(e);
            if (problem != null) {
                outcomes[i] = new Outcome(i, e.externalId(), "REJECTED", problem, null);
                continue;
            }
            try {
                outcomes[i] = tx.execute(s -> record(key, i, e));
            } catch (RuntimeException ex) {
                outcomes[i] = new Outcome(i, e.externalId(), "REJECTED",
                        ex instanceof ApiException ? ex.getMessage() : "Could not be saved", null);
            }
        }
        List<Outcome> list = List.of(outcomes);
        return new IngestResult(count(list, "ACCEPTED"), count(list, "DUPLICATE"), count(list, "UNKNOWN_DEVICE"),
                count(list, "REJECTED"), list);
    }

    private static int count(List<Outcome> list, String outcome) {
        return (int) list.stream().filter(o -> o.outcome().equals(outcome)).count();
    }

    private static String problem(Event e) {
        if (e.deviceId() == null || !e.deviceId().matches(DEVICE_ID)) {
            return "deviceId must be 1 to 80 letters, digits or : . _ / -";
        }
        if (e.kind() == null || !KINDS.contains(e.kind())) {
            return "kind must be one of " + String.join(", ", KINDS);
        }
        if (e.severity() != null && !SEVERITIES.contains(e.severity())) {
            return "severity must be one of " + String.join(", ", SEVERITIES);
        }
        if (e.occurredAt() == null) {
            return "occurredAt is needed";
        }
        if (e.occurredAt().isAfter(OffsetDateTime.now().plusMinutes(5))) {
            return "occurredAt is in the future";
        }
        if (e.occurredAt().isBefore(OffsetDateTime.now().minusDays(90))) {
            return "occurredAt is more than 90 days ago";
        }
        if (e.externalId() != null && (e.externalId().isBlank() || e.externalId().length() > 120)) {
            return "externalId must be 1 to 120 characters";
        }
        if (e.metric() != null && !e.metric().matches(METRIC)) {
            return "metric must be 1 to 40 lower-case letters, digits or _ . -";
        }
        if (e.kind().equals("USAGE")) {
            if (e.metric() == null || e.value() == null) {
                return "A usage event needs a metric and a value";
            }
            if (e.value().signum() < 0 || e.value().scale() > 3 || e.value().precision() - e.value().scale() > 15) {
                return "value must be zero or more, with at most 3 decimals";
            }
        }
        if (e.code() != null && e.code().length() > 60) {
            return "code must be at most 60 characters";
        }
        if (e.message() != null && e.message().length() > 1000) {
            return "message must be at most 1000 characters";
        }
        return null;
    }

    private Outcome record(IntegrationKeyFilter.Principal key, int index, Event e) {
        UUID entity = key.legalEntityId();
        Unit unit = jdbc.sql("""
                SELECT id, number, name, customer_id, status FROM service_assets
                WHERE legal_entity_id = :e AND device_id = :d FOR UPDATE
                """)
                .param("e", entity).param("d", e.deviceId()).query(Unit.class).optional().orElse(null);
        String severity = e.severity() == null ? "INFO" : e.severity();
        Long id = jdbc.sql("""
                INSERT INTO device_events (tenant_id, legal_entity_id, device_id, asset_id, external_id, kind, severity,
                    code, message, metric, value, occurred_at, key_id)
                VALUES (:tenant, :entity, :device, :asset, :external, :kind, :severity, :code, :message, :metric,
                    :value, :at, :key)
                ON CONFLICT (tenant_id, legal_entity_id, external_id) WHERE external_id IS NOT NULL DO NOTHING
                RETURNING id
                """)
                .param("tenant", TenantContext.require())
                .param("entity", entity)
                .param("device", e.deviceId())
                .param("asset", unit == null ? null : unit.id())
                .param("external", e.externalId())
                .param("kind", e.kind())
                .param("severity", severity)
                .param("code", Svc.blankToNull(e.code()))
                .param("message", Svc.blankToNull(e.message()))
                .param("metric", e.metric())
                .param("value", e.value())
                .param("at", e.occurredAt())
                .param("key", key.keyId())
                .query(Long.class)
                .optional()
                .orElse(null);
        if (id == null) {
            return new Outcome(index, e.externalId(), "DUPLICATE", "Already received", null);
        }
        if (unit == null) {
            return new Outcome(index, e.externalId(), "UNKNOWN_DEVICE",
                    "Kept; no asset has device id " + e.deviceId() + " yet", null);
        }
        jdbc.sql("""
                UPDATE service_assets SET last_seen_at = greatest(coalesce(last_seen_at, :at), :at) WHERE id = :id
                """).param("at", e.occurredAt()).param("id", unit.id()).update();
        String health = health(e.kind(), severity);
        if (health != null) {
            jdbc.sql("""
                    UPDATE service_assets SET health = :h, health_at = :at
                    WHERE id = :id AND (health_at IS NULL OR health_at <= :at)
                    """).param("h", health).param("at", e.occurredAt()).param("id", unit.id()).update();
        }
        String ticketNumber = null;
        String message = null;
        boolean fault = e.kind().equals("FAULT") && !severity.equals("INFO");
        boolean recovery = e.kind().equals("RECOVERY");
        if ((fault || recovery) && !unit.status().equals("RETIRED")) {
            UUID open = jdbc.sql(OPEN_MONITORING_TICKET).param("asset", unit.id()).query(UUID.class).optional()
                    .orElse(null);
            UUID ticket = open;
            if (fault && open == null) {
                try {
                    ticket = tickets.open(new TicketController.TicketRequest(entity, unit.customerId(), unit.id(),
                            null, subject(e, unit), describe(e), "FAULT",
                            severity.equals("CRITICAL") ? "CRITICAL" : "NORMAL", "MONITORING", "Device monitoring",
                            null, null, e.occurredAt().isAfter(OffsetDateTime.now())
                                    ? OffsetDateTime.now() : e.occurredAt()))
                            .ticket().id();
                    message = "Opened a ticket";
                } catch (ApiException ex) {
                    message = "Kept; no ticket opened: " + ex.getMessage();
                }
            } else if (open != null && (recovery || !notedRecently(open, e))) {
                tickets.addMonitoringNote(open, (recovery ? "Device reported it has recovered" : "Device fault again")
                        + ": " + describe(e), e.occurredAt());
                message = recovery ? "Noted the recovery on the open ticket" : "Added to the open ticket";
            } else if (open != null) {
                message = "Same fault as the open ticket's last hour";
            }
            if (ticket != null) {
                jdbc.sql("UPDATE device_events SET ticket_id = :t WHERE id = :id").param("t", ticket)
                        .param("id", id).update();
                ticketNumber = jdbc.sql("SELECT number FROM service_tickets WHERE id = :id").param("id", ticket)
                        .query(String.class).single();
            }
        }
        return new Outcome(index, e.externalId(), "ACCEPTED", message, ticketNumber);
    }

    /** OK, WARNING or FAULT for events that report health; null for heartbeats and usage. */
    static String health(String kind, String severity) {
        return switch (kind) {
            case "RECOVERY" -> "OK";
            case "HEALTH" -> switch (severity) {
                case "CRITICAL" -> "FAULT";
                case "WARNING" -> "WARNING";
                default -> "OK";
            };
            case "FAULT" -> severity.equals("CRITICAL") ? "FAULT" : "WARNING";
            default -> null;
        };
    }

    /** Whether a fault with the same code reached the ticket in the hour before. */
    private boolean notedRecently(UUID ticket, Event e) {
        return jdbc.sql("""
                SELECT count(*) > 0 FROM device_events
                WHERE ticket_id = :t AND kind = 'FAULT' AND code IS NOT DISTINCT FROM :code
                  AND occurred_at BETWEEN CAST(:at AS timestamptz) - interval '1 hour' AND :at
                """)
                .param("t", ticket).param("code", Svc.blankToNull(e.code())).param("at", e.occurredAt())
                .query(Boolean.class).single();
    }

    private static String subject(Event e, Unit unit) {
        String what = e.code() != null && !e.code().isBlank() ? e.code().trim()
                : e.message() != null && !e.message().isBlank() ? e.message().trim() : "fault";
        if (what.length() > 80) {
            what = what.substring(0, 77) + "...";
        }
        return "Device fault: " + what + " on " + unit.name();
    }

    private static String describe(Event e) {
        var sb = new StringBuilder();
        sb.append(e.severity() == null ? "INFO" : e.severity()).append(' ').append(e.kind().toLowerCase());
        if (e.code() != null && !e.code().isBlank()) {
            sb.append(' ').append(e.code().trim());
        }
        if (e.message() != null && !e.message().isBlank()) {
            sb.append(": ").append(e.message().trim());
        }
        sb.append(" (device ").append(e.deviceId()).append(", ").append(e.occurredAt()).append(')');
        return sb.toString();
    }

    // ---- views -----------------------------------------------------------------------------

    public record Device(UUID assetId, String assetNumber, String assetName, String customerName, String site,
            String status, String deviceId, String health, OffsetDateTime healthAt, OffsetDateTime lastSeenAt,
            boolean silent, UUID openTicketId, String openTicketNumber, long faultsLast7Days) {
    }

    public record UnknownDevice(String deviceId, long events, OffsetDateTime firstSeenAt, OffsetDateTime lastSeenAt,
            String lastKind, String lastMessage) {
    }

    public record EventRow(long id, String deviceId, UUID assetId, String assetNumber, String externalId,
            String kind, String severity, String code, String message, String metric, BigDecimal value,
            OffsetDateTime occurredAt, OffsetDateTime receivedAt, UUID ticketId, String ticketNumber,
            String keyName) {
    }

    public record LinkRequest(@NotNull UUID assetId, String deviceId) {
    }

    private record Linked(UUID legalEntityId, String number, String deviceId) {
    }

    /**
     * Assets with a device id, with their health and when they were last heard from. A device is
     * silent when nothing has come from it in the given hours (24 unless set).
     */
    @GetMapping("/api/v1/service/devices")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<Device> devices(@RequestParam UUID entityId, @RequestParam(required = false) Integer silentHours) {
        entities.require(entityId);
        int hours = silentHours == null ? 24 : Math.clamp(silentHours, 1, 24 * 90);
        return jdbc.sql("""
                SELECT a.id AS asset_id, a.number AS asset_number, a.name AS asset_name, cu.name AS customer_name,
                       a.site, a.status, a.device_id, a.health, a.health_at, a.last_seen_at,
                       (a.status <> 'RETIRED' AND (a.last_seen_at IS NULL
                           OR a.last_seen_at < now() - make_interval(hours => :hours))) AS silent,
                       t.id AS open_ticket_id, t.number AS open_ticket_number,
                       (SELECT count(*) FROM device_events e WHERE e.asset_id = a.id AND e.kind = 'FAULT'
                          AND e.occurred_at > now() - interval '7 days') AS faults_last7_days
                FROM service_assets a
                JOIN customers cu ON cu.id = a.customer_id
                LEFT JOIN LATERAL (
                    SELECT st.id, st.number FROM service_tickets st
                    WHERE st.asset_id = a.id AND st.channel = 'MONITORING' AND st.status IN ('NEW', 'IN_PROGRESS', 'WAITING')
                    ORDER BY st.opened_at DESC LIMIT 1) t ON true
                WHERE a.legal_entity_id = :entity AND a.device_id IS NOT NULL
                ORDER BY CASE a.health WHEN 'FAULT' THEN 0 WHEN 'WARNING' THEN 1 ELSE 2 END, a.last_seen_at NULLS FIRST,
                         a.number
                """)
                .param("entity", entityId)
                .param("hours", hours)
                .query(Device.class)
                .list();
    }

    /** Device ids that have sent events but are not on any asset yet. */
    @GetMapping("/api/v1/service/devices/unknown")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<UnknownDevice> unknown(@RequestParam UUID entityId) {
        entities.require(entityId);
        return jdbc.sql("""
                SELECT e.device_id, count(*) AS events, min(e.occurred_at) AS first_seen_at,
                       max(e.occurred_at) AS last_seen_at,
                       (array_agg(e.kind ORDER BY e.occurred_at DESC))[1] AS last_kind,
                       (array_agg(e.message ORDER BY e.occurred_at DESC))[1] AS last_message
                FROM device_events e
                WHERE e.legal_entity_id = :entity AND e.asset_id IS NULL
                GROUP BY e.device_id
                ORDER BY max(e.occurred_at) DESC
                LIMIT 200
                """)
                .param("entity", entityId)
                .query(UnknownDevice.class)
                .list();
    }

    @GetMapping("/api/v1/service/devices/events")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<EventRow> events(@RequestParam UUID entityId, @RequestParam(required = false) UUID assetId,
            @RequestParam(required = false) String deviceId, @RequestParam(required = false) String kind,
            @RequestParam(required = false) Integer limit) {
        entities.require(entityId);
        return jdbc.sql("""
                SELECT e.id, e.device_id, e.asset_id, a.number AS asset_number, e.external_id, e.kind, e.severity,
                       e.code, e.message, e.metric, e.value, e.occurred_at, e.received_at, e.ticket_id,
                       t.number AS ticket_number, k.name AS key_name
                FROM device_events e
                LEFT JOIN service_assets a ON a.id = e.asset_id
                LEFT JOIN service_tickets t ON t.id = e.ticket_id
                LEFT JOIN integration_keys k ON k.id = e.key_id
                WHERE e.legal_entity_id = :entity
                  AND (CAST(:asset AS uuid) IS NULL OR e.asset_id = :asset)
                  AND (CAST(:device AS text) IS NULL OR e.device_id = :device)
                  AND (CAST(:kind AS text) IS NULL OR e.kind = :kind)
                ORDER BY e.occurred_at DESC, e.id DESC
                LIMIT :limit
                """)
                .param("entity", entityId)
                .param("asset", assetId)
                .param("device", Svc.blankToNull(deviceId))
                .param("kind", Svc.blankToNull(kind))
                .param("limit", limit == null ? 100 : Math.clamp(limit, 1, 500))
                .query(EventRow.class)
                .list();
    }

    /**
     * Gives an asset the device id its platform knows it by, or clears it. Events already received
     * from that device are linked to the asset, and its health and last seen are taken from them.
     */
    @PutMapping("/api/v1/service/devices/link")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public Device link(@Valid @RequestBody LinkRequest r) {
        Linked asset = jdbc.sql("SELECT legal_entity_id, number, device_id FROM service_assets WHERE id = :id FOR UPDATE")
                .param("id", r.assetId()).query(Linked.class)
                .optional().orElseThrow(() -> Svc.notFound("Asset"));
        UUID entity = asset.legalEntityId();
        String number = asset.number();
        String deviceId = Svc.blankToNull(r.deviceId());
        if (deviceId != null && !deviceId.matches(DEVICE_ID)) {
            throw Svc.unprocessable("A device id is 1 to 80 letters, digits or : . _ / -");
        }
        if (deviceId != null) {
            String other = jdbc.sql("""
                    SELECT number FROM service_assets WHERE legal_entity_id = :e AND device_id = :d AND id <> :id
                    """).param("e", entity).param("d", deviceId).param("id", r.assetId()).query(String.class)
                    .optional().orElse(null);
            if (other != null) {
                throw new ApiException(HttpStatus.CONFLICT, other + " already has device id " + deviceId);
            }
        }
        jdbc.sql("""
                UPDATE service_assets SET device_id = :d, last_seen_at = NULL, health = NULL, health_at = NULL
                WHERE id = :id
                """).param("d", deviceId).param("id", r.assetId()).update();
        if (deviceId != null) {
            jdbc.sql("""
                    UPDATE device_events SET asset_id = :asset
                    WHERE legal_entity_id = :e AND device_id = :d AND asset_id IS NULL
                    """).param("asset", r.assetId()).param("e", entity).param("d", deviceId).update();
            jdbc.sql("""
                    UPDATE service_assets a SET last_seen_at = x.seen,
                           health = h.health, health_at = h.at
                    FROM (SELECT max(occurred_at) AS seen FROM device_events
                          WHERE legal_entity_id = :e AND device_id = :d) x
                    LEFT JOIN LATERAL (
                        SELECT CASE WHEN kind = 'RECOVERY' THEN 'OK'
                                    WHEN kind = 'FAULT' THEN CASE WHEN severity = 'CRITICAL' THEN 'FAULT' ELSE 'WARNING' END
                                    WHEN severity = 'CRITICAL' THEN 'FAULT' WHEN severity = 'WARNING' THEN 'WARNING'
                                    ELSE 'OK' END AS health,
                               occurred_at AS at
                        FROM device_events
                        WHERE legal_entity_id = :e AND device_id = :d AND kind IN ('HEALTH', 'FAULT', 'RECOVERY')
                        ORDER BY occurred_at DESC, id DESC LIMIT 1) h ON true
                    WHERE a.id = :asset
                    """).param("e", entity).param("d", deviceId).param("asset", r.assetId()).update();
        }
        audit.record(AuthenticatedUser.userId(), "ASSET_DEVICE_LINKED", "service_asset", r.assetId(),
                deviceId == null ? Map.of("number", number, "cleared", String.valueOf(asset.deviceId()))
                        : Map.of("number", number, "deviceId", deviceId));
        return devices(entity, null).stream().filter(d -> d.assetId().equals(r.assetId())).findFirst()
                .orElse(new Device(r.assetId(), number, null, null, null, null, null, null, null, null, false, null,
                        null, 0));
    }

}
