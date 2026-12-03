package ke.nexusprism.erp.projects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Sprints on software projects, with the hours booked to each. */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/sprints")
public class SprintController {

    private final JdbcClient jdbc;

    public SprintController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Sprint(UUID id, int number, String name, String goal, LocalDate startDate, LocalDate endDate,
            String status, Integer plannedPoints, Integer completedPoints, String reviewNotes, BigDecimal hours,
            BigDecimal cost, BigDecimal billableHours) {
    }

    public record SprintRequest(@NotBlank String name, String goal, @NotNull LocalDate startDate,
            @NotNull LocalDate endDate, String status, Integer plannedPoints, Integer completedPoints,
            String reviewNotes) {
    }

    @GetMapping
    @PreAuthorize("hasAuthority('projects.read') or hasAuthority('timesheets.record')")
    @Transactional(readOnly = true)
    public List<Sprint> list(@PathVariable UUID projectId) {
        Delivery.project(jdbc, projectId);
        return jdbc.sql("""
                SELECT s.id, s.number, s.name, s.goal, s.start_date, s.end_date, s.status, s.planned_points,
                       s.completed_points, s.review_notes,
                       coalesce(sum(t.hours), 0) AS hours,
                       coalesce(sum(t.cost) FILTER (WHERE t.status = 'APPROVED'), 0) AS cost,
                       coalesce(sum(t.hours) FILTER (WHERE t.billable), 0) AS billable_hours
                FROM project_sprints s
                LEFT JOIN timesheet_entries t ON t.sprint_id = s.id AND t.status <> 'REJECTED'
                WHERE s.project_id = :id
                GROUP BY s.id ORDER BY s.number
                """)
                .param("id", projectId)
                .query(Sprint.class)
                .list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Sprint> create(@PathVariable UUID projectId, @Valid @RequestBody SprintRequest r) {
        var project = Delivery.project(jdbc, projectId);
        validate(r);
        int number = jdbc.sql("SELECT coalesce(max(number), 0) + 1 FROM project_sprints WHERE project_id = :id")
                .param("id", projectId).query(Integer.class).single();
        jdbc.sql("""
                INSERT INTO project_sprints (tenant_id, legal_entity_id, project_id, number, name, goal, start_date,
                    end_date, status, planned_points, completed_points, review_notes)
                VALUES (:tenant, :entity, :project, :number, :name, :goal, :start, :end, :status, :planned, :completed,
                    :notes)
                """)
                .param("tenant", TenantContext.require())
                .param("entity", project.legalEntityId())
                .param("project", projectId)
                .param("number", number)
                .param("name", r.name().trim())
                .param("goal", Delivery.blankToNull(r.goal()))
                .param("start", r.startDate())
                .param("end", r.endDate())
                .param("status", r.status() == null ? "PLANNED" : r.status())
                .param("planned", r.plannedPoints())
                .param("completed", r.completedPoints())
                .param("notes", Delivery.blankToNull(r.reviewNotes()))
                .update();
        return list(projectId);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('projects.manage')")
    @Transactional
    public List<Sprint> update(@PathVariable UUID projectId, @PathVariable UUID id, @Valid @RequestBody SprintRequest r) {
        validate(r);
        int n = jdbc.sql("""
                UPDATE project_sprints SET name = :name, goal = :goal, start_date = :start, end_date = :end,
                       status = coalesce(:status, status), planned_points = :planned, completed_points = :completed,
                       review_notes = :notes
                WHERE id = :id AND project_id = :project
                """)
                .param("id", id)
                .param("project", projectId)
                .param("name", r.name().trim())
                .param("goal", Delivery.blankToNull(r.goal()))
                .param("start", r.startDate())
                .param("end", r.endDate())
                .param("status", r.status())
                .param("planned", r.plannedPoints())
                .param("completed", r.completedPoints())
                .param("notes", Delivery.blankToNull(r.reviewNotes()))
                .update();
        if (n == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Sprint not found on this project");
        }
        return list(projectId);
    }

    private static void validate(SprintRequest r) {
        if (r.endDate().isBefore(r.startDate())) {
            throw Delivery.unprocessable("The sprint cannot end before it starts");
        }
        if (r.status() != null && !List.of("PLANNED", "ACTIVE", "COMPLETED").contains(r.status())) {
            throw Delivery.unprocessable("Unknown sprint status " + r.status());
        }
        if ((r.plannedPoints() != null && r.plannedPoints() < 0) || (r.completedPoints() != null && r.completedPoints() < 0)) {
            throw Delivery.unprocessable("Story points cannot be negative");
        }
    }
}
