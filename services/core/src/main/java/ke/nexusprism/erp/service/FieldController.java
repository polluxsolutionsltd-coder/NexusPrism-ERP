package ke.nexusprism.erp.service;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.security.Permissions;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.dao.DuplicateKeyException;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The field app's server side. A technician downloads the tickets and maintenance visits
 * assigned to them, works them on the phone (with or without signal), and the phone sends
 * the queued work when it reconnects. Each queued action carries an id made on the phone,
 * so an action that arrives twice is applied once, and each action stands alone: one that
 * cannot be applied (someone cancelled the visit in the office meanwhile) is reported back
 * without holding up the rest.
 */
@RestController
@RequestMapping("/api/v1/field")
public class FieldController {

    /** Queued work older than this is refused rather than back-dated into the records. */
    static final int MAX_AGE_DAYS = 14;
    static final int MAX_ACTIONS = 200;
    static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final TicketController tickets;
    private final MaintenanceController maintenance;
    private final TransactionTemplate tx;

    public FieldController(JdbcClient jdbc, LegalEntityRepository entities, TicketController tickets,
            MaintenanceController maintenance, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.tickets = tickets;
        this.maintenance = maintenance;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public record Technician(UUID staffId, String code, String name, String jobTitle) {
    }

    public record Site(UUID assetId, String assetNumber, String assetName, String category, String manufacturer,
            String model, String serial, String site, String location, LocalDate warrantyUntil, String customerName,
            String customerPhone, String customerAddress) {
    }

    public record TicketJob(TicketController.Ticket ticket, List<TicketController.Update> updates, Site site) {
    }

    public record VisitJob(MaintenanceController.Visit visit, Site site) {
    }

    public record Jobs(Technician technician, List<TicketJob> tickets, List<VisitJob> visits,
            OffsetDateTime downloadedAt) {
    }

    public record Action(@NotNull UUID clientId, @NotNull String kind, @NotNull UUID targetId,
            @NotNull OffsetDateTime occurredAt, String note, BigDecimal hours, String status, String result,
            String findings, String certificateRef, String checklist) {
    }

    public record SyncRequest(@NotNull UUID entityId, @NotNull @Size(max = MAX_ACTIONS) List<@Valid Action> actions) {
    }

    /** APPLIED, ALREADY_APPLIED (sent before; nothing done again) or REJECTED with the reason. */
    public record Outcome(UUID clientId, String outcome, String message) {
    }

    public record SyncResult(List<Outcome> outcomes, Jobs jobs) {
    }

    /** Who the signed-in person is as a technician in this company, and the work assigned to them. */
    @GetMapping("/jobs")
    @PreAuthorize("hasAuthority('service.field')")
    @Transactional(readOnly = true)
    public Jobs jobs(@RequestParam UUID entityId) {
        entities.require(entityId);
        return jobsFor(entityId, technician(entityId));
    }

    /**
     * Applies work queued on the phone, in the order it was done, and returns what happened to
     * each action with the technician's fresh job list.
     */
    @PostMapping("/sync")
    @PreAuthorize("hasAuthority('service.field')")
    public SyncResult sync(@Valid @RequestBody SyncRequest r) {
        Technician me = tx.execute(s -> {
            entities.require(r.entityId());
            return technician(r.entityId());
        });
        List<Action> ordered = new ArrayList<>(r.actions());
        ordered.sort((a, b) -> a.occurredAt().compareTo(b.occurredAt()));
        List<Outcome> outcomes = new ArrayList<>();
        for (Action a : ordered) {
            outcomes.add(apply(r.entityId(), me, a));
        }
        Jobs jobs = tx.execute(s -> jobsFor(r.entityId(), me));
        return new SyncResult(outcomes, jobs);
    }

    private Outcome apply(UUID entityId, Technician me, Action a) {
        try {
            return tx.execute(s -> {
                boolean seen = jdbc.sql("SELECT count(*) FROM field_sync_actions WHERE client_id = :id")
                        .param("id", a.clientId()).query(Integer.class).single() > 0;
                if (seen) {
                    return new Outcome(a.clientId(), "ALREADY_APPLIED", null);
                }
                OffsetDateTime now = OffsetDateTime.now();
                OffsetDateTime at = a.occurredAt().isAfter(now) ? now : a.occurredAt();
                if (at.isBefore(now.minusDays(MAX_AGE_DAYS))) {
                    throw Svc.unprocessable("This was saved on the phone more than " + MAX_AGE_DAYS
                            + " days ago. Enter it in the office instead");
                }
                String label = switch (a.kind()) {
                    case "TICKET_UPDATE" -> applyTicket(entityId, me, a, at);
                    case "VISIT_COMPLETE" -> applyVisit(entityId, me, a, at);
                    default -> throw Svc.unprocessable("Unknown kind of field work " + a.kind());
                };
                jdbc.sql("""
                        INSERT INTO field_sync_actions (tenant_id, client_id, legal_entity_id, user_id, kind, target_id,
                            occurred_at)
                        VALUES (:tenant, :id, :entity, :user, :kind, :target, :at)
                        """)
                        .param("tenant", TenantContext.require())
                        .param("id", a.clientId())
                        .param("entity", entityId)
                        .param("user", AuthenticatedUser.userId())
                        .param("kind", a.kind())
                        .param("target", a.targetId())
                        .param("at", at)
                        .update();
                return new Outcome(a.clientId(), "APPLIED", label);
            });
        } catch (DuplicateKeyException e) {
            // The same action arrived twice at once; the other request applied it.
            return new Outcome(a.clientId(), "ALREADY_APPLIED", null);
        } catch (ApiException e) {
            return new Outcome(a.clientId(), "REJECTED", e.getMessage());
        }
    }

    private String applyTicket(UUID entityId, Technician me, Action a, OffsetDateTime at) {
        TicketController.Ticket t = tickets.detail(a.targetId()).ticket();
        requireMine(entityId, t.legalEntityId(), t.assignedTo(), me, t.number());
        String status = Svc.blankToNull(a.status());
        if (status != null && !List.of("IN_PROGRESS", "WAITING", "RESOLVED").contains(status)) {
            throw Svc.unprocessable("From the field a ticket can be started, put on hold or resolved");
        }
        tickets.applyUpdate(t.id(), new TicketController.UpdateRequest(a.note(), a.hours(), status, null), at, true);
        return t.number();
    }

    private String applyVisit(UUID entityId, Technician me, Action a, OffsetDateTime at) {
        MaintenanceController.Visit v = maintenance.visit(a.targetId());
        requireMine(entityId, v.legalEntityId(), v.assignedTo(), me, v.number());
        if (Svc.blankToNull(a.result()) == null) {
            throw Svc.unprocessable("Choose pass, fail or adjusted");
        }
        maintenance.completeVisit(v.id(), new MaintenanceController.CompleteRequest(
                at.atZoneSameInstant(NAIROBI).toLocalDate(), a.result().trim(), a.findings(), a.certificateRef(),
                a.hours(), a.checklist()));
        return v.number();
    }

    /** Technicians work their own jobs; service managers may work anyone's. */
    private void requireMine(UUID entityId, UUID jobEntity, UUID assignedTo, Technician me, String number) {
        if (!jobEntity.equals(entityId)) {
            throw Svc.notFound("Job");
        }
        if ((me == null || !me.staffId().equals(assignedTo)) && !has(Permissions.SERVICE_MANAGE)) {
            throw new ApiException(HttpStatus.FORBIDDEN, number + " is no longer assigned to you");
        }
    }

    private static boolean has(String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(g -> permission.equals(g.getAuthority()));
    }

    /** The employee record linked to the signed-in user in this company, if any. */
    private Technician technician(UUID entityId) {
        return jdbc.sql("""
                SELECT id AS staff_id, code, name, job_title FROM staff
                WHERE legal_entity_id = :entity AND user_id = :user AND is_active
                """)
                .param("entity", entityId)
                .param("user", AuthenticatedUser.userId())
                .query(Technician.class)
                .optional()
                .orElse(null);
    }

    private Jobs jobsFor(UUID entityId, Technician me) {
        if (me == null) {
            return new Jobs(null, List.of(), List.of(), OffsetDateTime.now());
        }
        List<TicketJob> ticketJobs = jdbc.sql(TicketController.SELECT_SQL + """
                 WHERE t.legal_entity_id = :entity AND t.assigned_to = :staff
                   AND t.status IN ('NEW', 'IN_PROGRESS', 'WAITING')
                 ORDER BY CASE t.priority WHEN 'CRITICAL' THEN 0 WHEN 'HIGH' THEN 1 WHEN 'NORMAL' THEN 2 ELSE 3 END,
                          t.resolve_due_at
                """)
                .param("entity", entityId)
                .param("staff", me.staffId())
                .query(TicketController.Ticket.class)
                .list()
                .stream()
                .map(t -> new TicketJob(t, tickets.detail(t.id()).updates(), site(t.assetId(), t.customerId())))
                .toList();
        List<VisitJob> visitJobs = jdbc.sql(MaintenanceController.VISIT_SQL + """
                 WHERE v.legal_entity_id = :entity AND v.assigned_to = :staff AND v.status = 'SCHEDULED'
                   AND v.scheduled_for <= current_date + 60
                 ORDER BY v.scheduled_for, v.number
                """)
                .param("entity", entityId)
                .param("staff", me.staffId())
                .query(MaintenanceController.Visit.class)
                .list()
                .stream()
                .map(v -> new VisitJob(v, site(v.assetId(), null)))
                .toList();
        return new Jobs(me, ticketJobs, visitJobs, OffsetDateTime.now());
    }

    /** What a technician needs to find the equipment and reach the customer. */
    private Site site(UUID assetId, UUID customerId) {
        if (assetId == null && customerId == null) {
            return null;
        }
        if (assetId == null) {
            return jdbc.sql("""
                    SELECT NULL::uuid AS asset_id, NULL AS asset_number, NULL AS asset_name, NULL AS category,
                           NULL AS manufacturer, NULL AS model, NULL AS serial, NULL AS site, NULL AS location,
                           NULL::date AS warranty_until, c.name AS customer_name, c.phone AS customer_phone,
                           c.address AS customer_address
                    FROM customers c WHERE c.id = :id
                    """).param("id", customerId).query(Site.class).optional().orElse(null);
        }
        return jdbc.sql("""
                SELECT a.id AS asset_id, a.number AS asset_number, a.name AS asset_name, a.category, a.manufacturer,
                       a.model, a.serial, a.site, a.location, a.warranty_until, c.name AS customer_name,
                       c.phone AS customer_phone, c.address AS customer_address
                FROM service_assets a JOIN customers c ON c.id = a.customer_id WHERE a.id = :id
                """).param("id", assetId).query(Site.class).optional().orElse(null);
    }
}
