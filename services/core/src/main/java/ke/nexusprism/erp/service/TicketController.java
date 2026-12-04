package ke.nexusprism.erp.service;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
 * The helpdesk: customer faults, requests and questions, timed against the response and
 * resolution targets of the service contract that covers them.
 */
@RestController
@RequestMapping("/api/v1/service/tickets")
public class TicketController {

    static final List<String> KINDS = List.of("FAULT", "REQUEST", "QUESTION", "CHANGE");
    static final List<String> PRIORITIES = List.of("CRITICAL", "HIGH", "NORMAL", "LOW");
    static final List<String> CHANNELS = List.of("PHONE", "EMAIL", "WHATSAPP", "SITE", "MONITORING", "OTHER");
    static final List<String> OPEN = List.of("NEW", "IN_PROGRESS", "WAITING");

    /** Where each status may move to. */
    private static final Map<String, List<String>> MOVES = Map.of(
            "NEW", List.of("IN_PROGRESS", "WAITING", "RESOLVED", "CANCELLED"),
            "IN_PROGRESS", List.of("WAITING", "RESOLVED", "CANCELLED"),
            "WAITING", List.of("IN_PROGRESS", "RESOLVED", "CANCELLED"),
            "RESOLVED", List.of("CLOSED", "IN_PROGRESS"),
            "CLOSED", List.of("IN_PROGRESS"),
            "CANCELLED", List.of());

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final SequenceService sequences;
    private final AuditService audit;

    public TicketController(JdbcClient jdbc, LegalEntityRepository entities, SequenceService sequences,
            AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.sequences = sequences;
        this.audit = audit;
    }

    public record Ticket(UUID id, UUID legalEntityId, String number, UUID customerId, String customerName,
            UUID assetId, String assetNumber, String assetName, String assetSite, UUID contractId,
            String contractNumber, String subject, String description, String kind, String priority, String channel,
            String reportedBy, String reporterContact, String status, UUID assignedTo, String assignedToName,
            String coverage, int responseHours, int resolveHours, OffsetDateTime openedAt,
            OffsetDateTime responseDueAt, OffsetDateTime resolveDueAt, OffsetDateTime firstResponseAt,
            OffsetDateTime waitingSince, OffsetDateTime resolvedAt, OffsetDateTime closedAt, String resolution,
            boolean responseBreached, boolean resolveBreached, BigDecimal hoursSpent, boolean chargeable) {
    }

    public record Update(long id, String note, BigDecimal hours, String fromStatus, String toStatus,
            String assignedToName, String createdByName, OffsetDateTime createdAt, boolean fromField) {
    }

    public record TicketDetail(Ticket ticket, List<Update> updates) {
    }

    public record TicketRequest(@NotNull UUID entityId, @NotNull UUID customerId, UUID assetId, UUID contractId,
            @NotBlank String subject, String description, String kind, String priority, String channel,
            String reportedBy, String reporterContact, UUID assignedTo, OffsetDateTime openedAt) {
    }

    public record UpdateRequest(String note, BigDecimal hours, String status, UUID assignedTo) {
    }

    public record Assignee(UUID id, String name, String jobTitle) {
    }

    public record Count(String key, int count) {
    }

    public record Summary(int open, int unassigned, int waiting, int responseBreached, int resolveBreached, int late,
            List<Count> openByPriority, int resolvedLast30Days, Integer resolvedOnTimePercent) {
    }

    static final String SELECT_SQL = """
            SELECT t.id, t.legal_entity_id, t.number, t.customer_id, cu.name AS customer_name, t.asset_id,
                   a.number AS asset_number, a.name AS asset_name, a.site AS asset_site, t.contract_id,
                   c.number AS contract_number, t.subject, t.description, t.kind, t.priority, t.channel,
                   t.reported_by, t.reporter_contact, t.status, t.assigned_to, s.name AS assigned_to_name, t.coverage,
                   t.response_hours, t.resolve_hours, t.opened_at, t.response_due_at, t.resolve_due_at,
                   t.first_response_at, t.waiting_since, t.resolved_at, t.closed_at, t.resolution,
                   (t.status <> 'CANCELLED' AND coalesce(t.first_response_at, now()) > t.response_due_at)
                       AS response_breached,
                   (t.status <> 'CANCELLED' AND coalesce(t.resolved_at, t.waiting_since, now()) > t.resolve_due_at)
                       AS resolve_breached,
                   coalesce((SELECT sum(u.hours) FROM service_ticket_updates u WHERE u.ticket_id = t.id), 0)
                       AS hours_spent,
                   (t.contract_id IS NULL AND NOT coalesce(a.warranty_until >= t.opened_at::date, false)) AS chargeable
            FROM service_tickets t
            JOIN customers cu ON cu.id = t.customer_id
            LEFT JOIN service_assets a ON a.id = t.asset_id
            LEFT JOIN service_contracts c ON c.id = t.contract_id
            LEFT JOIN staff s ON s.id = t.assigned_to
            """;

    @GetMapping
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<Ticket> list(@RequestParam UUID entityId, @RequestParam(required = false) String view,
            @RequestParam(required = false) UUID customerId, @RequestParam(required = false) UUID assetId,
            @RequestParam(required = false) UUID contractId, @RequestParam(required = false) String priority,
            @RequestParam(required = false) UUID assignedTo, @RequestParam(required = false) String q) {
        entities.require(entityId);
        // view: OPEN (default), MINE (open and assigned to me), BREACHED (open and late), ALL
        String v = view == null ? "OPEN" : view.toUpperCase();
        UUID me = v.equals("MINE") ? jdbc.sql("SELECT id FROM staff WHERE legal_entity_id = :e AND user_id = :u")
                .param("e", entityId).param("u", AuthenticatedUser.userId()).query(UUID.class).optional()
                .orElse(new UUID(0, 0)) : null;
        return jdbc.sql("SELECT * FROM (" + SELECT_SQL + """
                    WHERE t.legal_entity_id = :entity
                      AND (CAST(:customer AS uuid) IS NULL OR t.customer_id = :customer)
                      AND (CAST(:asset AS uuid) IS NULL OR t.asset_id = :asset)
                      AND (CAST(:contract AS uuid) IS NULL OR t.contract_id = :contract)
                      AND (CAST(:priority AS text) IS NULL OR t.priority = :priority)
                      AND (CAST(:assignee AS uuid) IS NULL OR t.assigned_to = :assignee)
                      AND (CAST(:me AS uuid) IS NULL OR t.assigned_to = :me)
                      AND (CAST(:q AS text) IS NULL OR concat_ws(' ', t.number, t.subject, t.reported_by, cu.name,
                            a.number, a.name, a.serial) ILIKE '%' || :q || '%')
                ) x
                WHERE (:view = 'ALL' OR x.status IN ('NEW', 'IN_PROGRESS', 'WAITING'))
                  AND (:view <> 'BREACHED' OR x.response_breached OR x.resolve_breached)
                ORDER BY CASE WHEN x.status IN ('NEW', 'IN_PROGRESS', 'WAITING') THEN 0 ELSE 1 END,
                         CASE x.priority WHEN 'CRITICAL' THEN 0 WHEN 'HIGH' THEN 1 WHEN 'NORMAL' THEN 2 ELSE 3 END,
                         x.resolve_due_at, x.opened_at DESC
                LIMIT 1000
                """)
                .param("entity", entityId)
                .param("customer", customerId)
                .param("asset", assetId)
                .param("contract", contractId)
                .param("priority", Svc.blankToNull(priority))
                .param("assignee", assignedTo)
                .param("me", me)
                .param("q", Svc.blankToNull(q))
                .param("view", v)
                .query(Ticket.class)
                .list();
    }

    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public Summary summary(@RequestParam UUID entityId) {
        entities.require(entityId);
        List<Ticket> open = list(entityId, "OPEN", null, null, null, null, null, null);
        List<Count> byPriority = PRIORITIES.stream()
                .map(p -> new Count(p, (int) open.stream().filter(t -> t.priority().equals(p)).count()))
                .toList();
        var resolved = jdbc.sql("""
                SELECT count(*) AS n, count(*) FILTER (WHERE resolved_at <= resolve_due_at) AS on_time
                FROM service_tickets
                WHERE legal_entity_id = :entity AND resolved_at >= now() - interval '30 days'
                  AND status IN ('RESOLVED', 'CLOSED')
                """)
                .param("entity", entityId)
                .query((rs, n) -> new int[] {rs.getInt("n"), rs.getInt("on_time")})
                .single();
        return new Summary(open.size(), (int) open.stream().filter(t -> t.assignedTo() == null).count(),
                (int) open.stream().filter(t -> t.status().equals("WAITING")).count(),
                (int) open.stream().filter(Ticket::responseBreached).count(),
                (int) open.stream().filter(Ticket::resolveBreached).count(),
                (int) open.stream().filter(t -> t.responseBreached() || t.resolveBreached()).count(), byPriority,
                resolved[0],
                resolved[0] == 0 ? null : Math.round(resolved[1] * 100f / resolved[0]));
    }

    /** Active staff of the company who can take tickets. */
    @GetMapping("/assignees")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public List<Assignee> assignees(@RequestParam UUID entityId) {
        entities.require(entityId);
        return jdbc.sql("SELECT id, name, job_title FROM staff WHERE legal_entity_id = :e AND is_active ORDER BY name")
                .param("e", entityId)
                .query(Assignee.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('service.read')")
    @Transactional(readOnly = true)
    public TicketDetail get(@PathVariable UUID id) {
        return detail(id);
    }

    /** A ticket with its history. Callers check access; the field app uses it for assigned jobs. */
    public TicketDetail detail(UUID id) {
        Ticket t = find(id);
        List<Update> updates = jdbc.sql("""
                SELECT u.id, u.note, u.hours, u.from_status, u.to_status, s.name AS assigned_to_name,
                       us.full_name AS created_by_name, u.created_at, u.from_field
                FROM service_ticket_updates u
                LEFT JOIN staff s ON s.id = u.assigned_to
                LEFT JOIN users us ON us.id = u.created_by
                WHERE u.ticket_id = :id ORDER BY u.id
                """)
                .param("id", id)
                .query(Update.class)
                .list();
        return new TicketDetail(t, updates);
    }

    Ticket find(UUID id) {
        return jdbc.sql(SELECT_SQL + " WHERE t.id = :id").param("id", id).query(Ticket.class).optional()
                .orElseThrow(() -> Svc.notFound("Ticket"));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public TicketDetail create(@Valid @RequestBody TicketRequest r) {
        return open(r);
    }

    /** Logs a ticket. Callers check access; device monitoring uses it with no signed-in user. */
    public TicketDetail open(TicketRequest r) {
        entities.require(r.entityId());
        validate(r);
        OffsetDateTime opened = r.openedAt() == null ? OffsetDateTime.now() : r.openedAt();
        if (opened.isAfter(OffsetDateTime.now().plusMinutes(5))) {
            throw Svc.unprocessable("A ticket cannot be logged in the future");
        }
        UUID contract = contractFor(r);
        Terms terms = terms(contract, priority(r));
        Set<LocalDate> holidays = holidays();
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO service_tickets (id, tenant_id, legal_entity_id, number, customer_id, asset_id, contract_id,
                    subject, description, kind, priority, channel, reported_by, reporter_contact, assigned_to,
                    coverage, response_hours, resolve_hours, opened_at, response_due_at, resolve_due_at, created_by)
                VALUES (:id, :tenant, :entity, :number, :customer, :asset, :contract, :subject, :description, :kind,
                    :priority, :channel, :reportedBy, :contact, :assignee, :coverage, :responseHours, :resolveHours,
                    :opened, :responseDue, :resolveDue, :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", r.entityId())
                .param("number", sequences.next(r.entityId(), "TKT"))
                .param("customer", r.customerId())
                .param("asset", r.assetId())
                .param("contract", contract)
                .param("subject", r.subject().trim())
                .param("description", Svc.blankToNull(r.description()))
                .param("kind", r.kind() == null ? "FAULT" : r.kind())
                .param("priority", priority(r))
                .param("channel", r.channel() == null ? "PHONE" : r.channel())
                .param("reportedBy", Svc.blankToNull(r.reportedBy()))
                .param("contact", Svc.blankToNull(r.reporterContact()))
                .param("assignee", r.assignedTo())
                .param("coverage", terms.coverage())
                .param("responseHours", terms.response())
                .param("resolveHours", terms.resolve())
                .param("opened", opened)
                .param("responseDue", SlaClock.addHours(opened, terms.response(), terms.coverage(), holidays))
                .param("resolveDue", SlaClock.addHours(opened, terms.resolve(), terms.coverage(), holidays))
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
        if (r.assignedTo() != null) {
            insertUpdate(r.entityId(), id, null, null, null, null, r.assignedTo());
        }
        audit.record(AuthenticatedUser.userIdOrNull(), "TICKET_LOGGED", "service_ticket", id,
                Map.of("number", find(id).number()));
        return detail(id);
    }

    /**
     * Corrects a ticket's details. A new priority, asset or contract resets the targets from when
     * the ticket was logged, keeping any time spent waiting on the customer.
     */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public TicketDetail update(@PathVariable UUID id, @Valid @RequestBody TicketRequest r) {
        Ticket t = lock(id);
        if (!t.legalEntityId().equals(r.entityId())) {
            throw Svc.unprocessable("A ticket cannot move to another company");
        }
        validate(r);
        UUID contract = r.contractId() != null || r.assetId() != null ? contractFor(r) : null;
        boolean retime = !priority(r).equals(t.priority()) || !java.util.Objects.equals(contract, t.contractId());
        jdbc.sql("""
                UPDATE service_tickets SET customer_id = :customer, asset_id = :asset, contract_id = :contract,
                       subject = :subject, description = :description, kind = :kind, priority = :priority,
                       channel = :channel, reported_by = :reportedBy, reporter_contact = :contact
                WHERE id = :id
                """)
                .param("customer", r.customerId())
                .param("asset", r.assetId())
                .param("contract", contract)
                .param("subject", r.subject().trim())
                .param("description", Svc.blankToNull(r.description()))
                .param("kind", r.kind() == null ? "FAULT" : r.kind())
                .param("priority", priority(r))
                .param("channel", r.channel() == null ? "PHONE" : r.channel())
                .param("reportedBy", Svc.blankToNull(r.reportedBy()))
                .param("contact", Svc.blankToNull(r.reporterContact()))
                .param("id", id)
                .update();
        if (retime) {
            Terms terms = terms(contract, priority(r));
            Set<LocalDate> holidays = holidays();
            int paused = jdbc.sql("SELECT paused_minutes FROM service_tickets WHERE id = :id").param("id", id)
                    .query(Integer.class).single();
            OffsetDateTime resolveDue = SlaClock.addHours(t.openedAt(), terms.resolve(), terms.coverage(), holidays);
            jdbc.sql("""
                    UPDATE service_tickets SET coverage = :coverage, response_hours = :rh, resolve_hours = :xh,
                           response_due_at = :responseDue, resolve_due_at = :resolveDue
                    WHERE id = :id
                    """)
                    .param("coverage", terms.coverage())
                    .param("rh", terms.response())
                    .param("xh", terms.resolve())
                    .param("responseDue", SlaClock.addHours(t.openedAt(), terms.response(), terms.coverage(), holidays))
                    .param("resolveDue", SlaClock.addMinutes(resolveDue, paused, terms.coverage(), holidays))
                    .param("id", id)
                    .update();
            insertUpdate(t.legalEntityId(), id, "Priority " + priority(r).toLowerCase() + ": respond within "
                    + terms.response() + " h, resolve within " + terms.resolve() + " h ("
                    + (terms.coverage().equals("ALWAYS") ? "24/7" : "business hours") + ")", null, null, null, null);
        }
        audit.record(AuthenticatedUser.userId(), "TICKET_UPDATED", "service_ticket", id, Map.of("number", t.number()));
        return get(id);
    }

    /**
     * Adds a note, hours worked, a new status or a new assignee. The first note or status
     * change counts as the response. Resolving needs a note, which becomes the resolution.
     * Time spent waiting on the customer is added to the resolution deadline.
     */
    @PostMapping("/{id}/updates")
    @PreAuthorize("hasAuthority('service.manage')")
    @Transactional
    public TicketDetail addUpdate(@PathVariable UUID id, @RequestBody UpdateRequest r) {
        return applyUpdate(id, r, OffsetDateTime.now(), false);
    }

    /**
     * Adds a note, time, status change or reassignment to a ticket, as made at the given time.
     * The field app passes the time the technician did it on the phone, which may be hours
     * before it reaches the server; it is never earlier than the ticket's latest status change, so
     * the status history stays in order. Callers check access.
     */
    public TicketDetail applyUpdate(UUID id, UpdateRequest r, OffsetDateTime at, boolean fromField) {
        Ticket t = lock(id);
        String note = Svc.blankToNull(r.note());
        String to = Svc.blankToNull(r.status());
        boolean reassign = r.assignedTo() != null && !r.assignedTo().equals(t.assignedTo());
        if (note == null && r.hours() == null && to == null && !reassign) {
            throw Svc.unprocessable("Write a note, record time, change the status or assign someone");
        }
        if (r.hours() != null && (r.hours().signum() <= 0 || r.hours().compareTo(BigDecimal.valueOf(24)) > 0)) {
            throw Svc.unprocessable("Hours must be more than 0 and at most 24");
        }
        if (to != null && to.equals(t.status())) {
            to = null;
        }
        if (to != null && !MOVES.getOrDefault(t.status(), List.of()).contains(to)) {
            throw Svc.unprocessable("A " + t.status().toLowerCase().replace('_', ' ') + " ticket cannot be moved to "
                    + to.toLowerCase().replace('_', ' '));
        }
        if (to == null && t.status().equals("CANCELLED")) {
            throw Svc.unprocessable(t.number() + " has been cancelled");
        }
        if ("RESOLVED".equals(to) && note == null) {
            throw Svc.unprocessable("Describe how it was resolved");
        }
        if (reassign) {
            requireStaff(t.legalEntityId(), r.assignedTo());
        }
        OffsetDateTime now = at;
        OffsetDateTime latest = jdbc.sql("""
                        SELECT max(created_at) FROM service_ticket_updates WHERE ticket_id = :id AND to_status IS NOT NULL
                        """)
                .param("id", id).query(OffsetDateTime.class).optional().orElse(null);
        for (OffsetDateTime floor : new OffsetDateTime[] {t.openedAt(), t.waitingSince(), latest}) {
            if (floor != null && now.isBefore(floor)) {
                now = floor;
            }
        }
        if (to != null) {
            Set<LocalDate> holidays = holidays();
            if (t.status().equals("WAITING")) {
                long waited = SlaClock.minutesBetween(t.waitingSince(), now, t.coverage(), holidays);
                jdbc.sql("""
                        UPDATE service_tickets SET paused_minutes = paused_minutes + :waited,
                               resolve_due_at = :due
                        WHERE id = :id
                        """)
                        .param("waited", (int) waited)
                        .param("due", SlaClock.addMinutes(t.resolveDueAt(), waited, t.coverage(), holidays))
                        .param("id", id)
                        .update();
            }
            jdbc.sql("""
                    UPDATE service_tickets SET status = :to,
                           waiting_since = CASE WHEN :to = 'WAITING' THEN :now END,
                           resolved_at = CASE WHEN :to = 'RESOLVED' THEN :now WHEN :to = 'CLOSED' THEN resolved_at END,
                           resolution = CASE WHEN :to = 'RESOLVED' THEN :note ELSE resolution END,
                           closed_at = CASE WHEN :to = 'CLOSED' THEN :now END
                    WHERE id = :id
                    """)
                    .param("to", to)
                    .param("now", now)
                    .param("note", note)
                    .param("id", id)
                    .update();
        }
        if (reassign) {
            jdbc.sql("UPDATE service_tickets SET assigned_to = :a WHERE id = :id").param("a", r.assignedTo())
                    .param("id", id).update();
        }
        if (t.firstResponseAt() == null && (note != null || to != null)) {
            jdbc.sql("UPDATE service_tickets SET first_response_at = :now WHERE id = :id").param("now", now)
                    .param("id", id).update();
        }
        insertUpdate(t.legalEntityId(), id, note, r.hours(), to == null ? null : t.status(), to,
                reassign ? r.assignedTo() : null, now, fromField);
        if (to != null) {
            audit.record(AuthenticatedUser.userIdOrNull(), "TICKET_" + to, "service_ticket", id,
                    Map.of("number", t.number()));
        }
        return detail(id);
    }

    /**
     * Adds a note from device monitoring. It is not a response to the customer, so it leaves
     * the response clock and status alone. Callers check access.
     */
    public void addMonitoringNote(UUID id, String note, OffsetDateTime at) {
        Ticket t = find(id);
        OffsetDateTime when = at.isBefore(t.openedAt()) ? t.openedAt() : at;
        insertUpdate(t.legalEntityId(), id, note, null, null, null, null, when, false);
    }

    // ---- helpers ---------------------------------------------------------------------------

    record Terms(String coverage, int response, int resolve) {
    }

    /** The contract's targets for the priority, or the defaults in business hours. */
    private Terms terms(UUID contractId, String priority) {
        if (contractId == null) {
            ContractController.Sla s = ContractController.DEFAULT_SLA;
            return pick("BUSINESS", s, priority);
        }
        var row = jdbc.sql("""
                SELECT coverage, response_critical, resolve_critical, response_high, resolve_high, response_normal,
                       resolve_normal, response_low, resolve_low
                FROM service_contracts WHERE id = :id
                """)
                .param("id", contractId)
                .query((rs, n) -> new Object[] {rs.getString(1), new ContractController.Sla(rs.getInt(2), rs.getInt(3),
                        rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getInt(7), rs.getInt(8), rs.getInt(9))})
                .single();
        return pick((String) row[0], (ContractController.Sla) row[1], priority);
    }

    private static Terms pick(String coverage, ContractController.Sla s, String priority) {
        return switch (priority) {
            case "CRITICAL" -> new Terms(coverage, s.responseCritical(), s.resolveCritical());
            case "HIGH" -> new Terms(coverage, s.responseHigh(), s.resolveHigh());
            case "LOW" -> new Terms(coverage, s.responseLow(), s.resolveLow());
            default -> new Terms(coverage, s.responseNormal(), s.resolveNormal());
        };
    }

    /**
     * The contract the ticket falls under: the one given, else a live contract covering the asset
     * (the latest to start), else none.
     */
    private UUID contractFor(TicketRequest r) {
        if (r.contractId() != null) {
            var c = jdbc.sql("SELECT customer_id, legal_entity_id, status FROM service_contracts WHERE id = :id")
                    .param("id", r.contractId())
                    .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.getString(3)})
                    .optional()
                    .orElseThrow(() -> Svc.unprocessable("Unknown service contract"));
            if (!r.customerId().equals(c[0]) || !r.entityId().equals(c[1])) {
                throw Svc.unprocessable("That contract is for another customer or company");
            }
            if (!c[2].equals("ACTIVE")) {
                throw Svc.unprocessable("That contract is " + ((String) c[2]).toLowerCase());
            }
            return r.contractId();
        }
        if (r.assetId() == null) {
            return null;
        }
        return jdbc.sql("""
                SELECT c.id FROM service_contract_assets ca JOIN service_contracts c ON c.id = ca.contract_id
                WHERE ca.asset_id = :asset AND\s""" + AssetController.LIVE_CONTRACT + """
                ORDER BY c.start_date DESC LIMIT 1
                """)
                .param("asset", r.assetId())
                .query(UUID.class)
                .optional()
                .orElse(null);
    }

    private void validate(TicketRequest r) {
        Svc.requireCustomer(jdbc, r.customerId());
        if (r.kind() != null && !KINDS.contains(r.kind())) {
            throw Svc.unprocessable("Unknown ticket type " + r.kind());
        }
        if (r.priority() != null && !PRIORITIES.contains(r.priority())) {
            throw Svc.unprocessable("Unknown priority " + r.priority());
        }
        if (r.channel() != null && !CHANNELS.contains(r.channel())) {
            throw Svc.unprocessable("Unknown channel " + r.channel());
        }
        if (r.assetId() != null) {
            var a = jdbc.sql("SELECT customer_id, legal_entity_id FROM service_assets WHERE id = :id")
                    .param("id", r.assetId())
                    .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)})
                    .optional()
                    .orElseThrow(() -> Svc.unprocessable("Unknown asset"));
            if (!a[0].equals(r.customerId()) || !a[1].equals(r.entityId())) {
                throw Svc.unprocessable("That asset belongs to another customer or company");
            }
        }
        if (r.assignedTo() != null) {
            requireStaff(r.entityId(), r.assignedTo());
        }
    }

    private void requireStaff(UUID entityId, UUID staffId) {
        boolean ok = jdbc.sql("SELECT count(*) > 0 FROM staff WHERE id = :id AND legal_entity_id = :e AND is_active")
                .param("id", staffId).param("e", entityId).query(Boolean.class).single();
        if (!ok) {
            throw Svc.unprocessable("Choose an active member of staff in this company");
        }
    }

    private static String priority(TicketRequest r) {
        return r.priority() == null ? "NORMAL" : r.priority();
    }

    private Set<LocalDate> holidays() {
        return new HashSet<>(jdbc.sql("SELECT holiday_date FROM public_holidays").query(LocalDate.class).list());
    }

    private Ticket lock(UUID id) {
        jdbc.sql("SELECT id FROM service_tickets WHERE id = :id FOR UPDATE").param("id", id).query(UUID.class)
                .optional().orElseThrow(() -> Svc.notFound("Ticket"));
        return find(id);
    }

    private void insertUpdate(UUID entityId, UUID ticketId, String note, BigDecimal hours, String from, String to,
            UUID assignee) {
        insertUpdate(entityId, ticketId, note, hours, from, to, assignee, OffsetDateTime.now(), false);
    }

    private void insertUpdate(UUID entityId, UUID ticketId, String note, BigDecimal hours, String from, String to,
            UUID assignee, OffsetDateTime at, boolean fromField) {
        jdbc.sql("""
                INSERT INTO service_ticket_updates (tenant_id, legal_entity_id, ticket_id, note, hours, from_status,
                    to_status, assigned_to, created_by, created_at, from_field)
                VALUES (:tenant, :entity, :ticket, :note, :hours, :from, :to, :assignee, :user, :at, :field)
                """)
                .param("at", at)
                .param("field", fromField)
                .param("tenant", TenantContext.require())
                .param("entity", entityId)
                .param("ticket", ticketId)
                .param("note", note)
                .param("hours", hours)
                .param("from", from)
                .param("to", to)
                .param("assignee", assignee)
                .param("user", AuthenticatedUser.userIdOrNull())
                .update();
    }
}
