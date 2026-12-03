package ke.nexusprism.erp.hr;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Leave: types and public holidays, requests and their approval, and each person's balances.
 * Anyone with an employee record may ask for leave for themselves; approving takes
 * {@code leave.approve}, and nobody approves their own.
 */
@RestController
@RequestMapping("/api/v1/hr")
public class LeaveController {

    private final JdbcClient jdbc;
    private final LegalEntityRepository entities;
    private final AuditService audit;

    public LeaveController(JdbcClient jdbc, LegalEntityRepository entities, AuditService audit) {
        this.jdbc = jdbc;
        this.entities = entities;
        this.audit = audit;
    }

    // -----------------------------------------------------------------------------
    // Leave types
    // -----------------------------------------------------------------------------

    public record LeaveType(UUID id, String code, String name, BigDecimal daysPerYear, String counts, boolean isPaid,
            boolean proRata, BigDecimal carryForward, String gender, boolean isActive) {
    }

    public record LeaveTypeRequest(@NotBlank String code, @NotBlank String name, BigDecimal daysPerYear, String counts,
            Boolean isPaid, Boolean proRata, BigDecimal carryForward, String gender, Boolean isActive) {
    }

    private static final String TYPE_SQL = """
            SELECT id, code, name, days_per_year, counts, is_paid, pro_rata, carry_forward, gender, is_active
            FROM leave_types
            """;

    @GetMapping("/leave-types")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public List<LeaveType> types() {
        return jdbc.sql(TYPE_SQL + " ORDER BY is_active DESC, code = 'ANNUAL' DESC, name").query(LeaveType.class).list();
    }

    @PostMapping("/leave-types")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public List<LeaveType> createType(@Valid @RequestBody LeaveTypeRequest r) {
        validate(r);
        try {
            jdbc.sql("""
                    INSERT INTO leave_types (tenant_id, code, name, days_per_year, counts, is_paid, pro_rata,
                        carry_forward, gender)
                    VALUES (:tenant, :code, :name, :days, :counts, :paid, :proRata, :carry, :gender)
                    """)
                    .param("tenant", TenantContext.require())
                    .param("code", r.code().trim().toUpperCase())
                    .params(typeParams(r))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "There is already a leave type " + r.code().trim().toUpperCase());
        }
        return types();
    }

    @PutMapping("/leave-types/{id}")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public List<LeaveType> updateType(@PathVariable UUID id, @Valid @RequestBody LeaveTypeRequest r) {
        validate(r);
        int n = jdbc.sql("""
                UPDATE leave_types SET name = :name, days_per_year = :days, counts = :counts, is_paid = :paid,
                       pro_rata = :proRata, carry_forward = :carry, gender = :gender,
                       is_active = coalesce(CAST(:active AS boolean), is_active)
                WHERE id = :id
                """)
                .param("id", id)
                .param("active", r.isActive())
                .params(typeParams(r))
                .update();
        if (n == 0) {
            throw Hr.notFound("Leave type");
        }
        return types();
    }

    private static void validate(LeaveTypeRequest r) {
        if (!r.code().trim().toUpperCase().matches("^[A-Z][A-Z0-9_]{1,19}$")) {
            throw Hr.unprocessable("Use 2 to 20 capital letters, digits or underscores for the code");
        }
        if (r.counts() != null && !Set.of("WORKING", "CALENDAR").contains(r.counts())) {
            throw Hr.unprocessable("Leave is counted in WORKING or CALENDAR days");
        }
        if (r.daysPerYear() != null && (r.daysPerYear().signum() < 0 || r.daysPerYear().compareTo(BigDecimal.valueOf(366)) > 0)) {
            throw Hr.unprocessable("Days a year must be between 0 and 366");
        }
        if (r.carryForward() != null && r.carryForward().signum() < 0) {
            throw Hr.unprocessable("Days carried forward cannot be negative");
        }
        if (r.gender() != null && !r.gender().isBlank() && !Set.of("FEMALE", "MALE").contains(r.gender())) {
            throw Hr.unprocessable("Gender is FEMALE or MALE, or left blank");
        }
    }

    private static Map<String, Object> typeParams(LeaveTypeRequest r) {
        var m = new java.util.HashMap<String, Object>();
        m.put("name", r.name().trim());
        m.put("days", r.daysPerYear());
        m.put("counts", r.counts() == null ? "WORKING" : r.counts());
        m.put("paid", r.isPaid() == null || r.isPaid());
        m.put("proRata", r.proRata() != null && r.proRata());
        m.put("carry", r.carryForward() == null ? BigDecimal.ZERO : r.carryForward());
        m.put("gender", Hr.blankToNull(r.gender()));
        return m;
    }

    private LeaveType type(UUID id) {
        return jdbc.sql(TYPE_SQL + " WHERE id = :id").param("id", id).query(LeaveType.class).optional()
                .orElseThrow(() -> Hr.notFound("Leave type"));
    }

    // -----------------------------------------------------------------------------
    // Public holidays
    // -----------------------------------------------------------------------------

    public record Holiday(LocalDate holidayDate, String name) {
    }

    @GetMapping("/holidays")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public List<Holiday> holidays(@RequestParam int year) {
        return jdbc.sql("""
                SELECT holiday_date, name FROM public_holidays
                WHERE holiday_date BETWEEN make_date(:year, 1, 1) AND make_date(:year, 12, 31)
                ORDER BY holiday_date
                """)
                .param("year", year)
                .query(Holiday.class)
                .list();
    }

    @PostMapping("/holidays")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public List<Holiday> addHoliday(@Valid @RequestBody HolidayRequest r) {
        jdbc.sql("""
                INSERT INTO public_holidays (tenant_id, holiday_date, name) VALUES (:tenant, :date, :name)
                ON CONFLICT (tenant_id, holiday_date) DO UPDATE SET name = EXCLUDED.name
                """)
                .param("tenant", TenantContext.require())
                .param("date", r.holidayDate())
                .param("name", r.name().trim())
                .update();
        return holidays(r.holidayDate().getYear());
    }

    public record HolidayRequest(@NotNull LocalDate holidayDate, @NotBlank String name) {
    }

    @DeleteMapping("/holidays/{date}")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public List<Holiday> deleteHoliday(@PathVariable LocalDate date) {
        jdbc.sql("DELETE FROM public_holidays WHERE holiday_date = :date").param("date", date).update();
        return holidays(date.getYear());
    }

    /** Adds Kenya's regular public holidays for a year; ones already there are kept. */
    @PostMapping("/holidays/kenya")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public List<Holiday> addKenyaHolidays(@RequestParam int year) {
        if (year < 2000 || year > 2100) {
            throw Hr.unprocessable("Choose a year between 2000 and 2100");
        }
        Hr.kenyaHolidays(year).forEach((date, name) -> jdbc.sql("""
                INSERT INTO public_holidays (tenant_id, holiday_date, name) VALUES (:tenant, :date, :name)
                ON CONFLICT DO NOTHING
                """)
                .param("tenant", TenantContext.require())
                .param("date", date)
                .param("name", name)
                .update());
        return holidays(year);
    }

    private Set<LocalDate> holidaySet(LocalDate from, LocalDate to) {
        return new HashSet<>(jdbc.sql("SELECT holiday_date FROM public_holidays WHERE holiday_date BETWEEN :from AND :to")
                .param("from", from)
                .param("to", to)
                .query(LocalDate.class)
                .list());
    }

    // -----------------------------------------------------------------------------
    // Requests
    // -----------------------------------------------------------------------------

    public record Request(UUID id, UUID staffId, String staffCode, String staffName, UUID leaveTypeId,
            String typeCode, String typeName, LocalDate startDate, LocalDate endDate, BigDecimal days, String reason,
            String cover, String status, String decisionNote, String requestedByName, OffsetDateTime requestedAt,
            String decidedByName, OffsetDateTime decidedAt) {
    }

    public record LeaveRequest(@NotNull UUID entityId, UUID staffId, @NotNull UUID leaveTypeId,
            @NotNull LocalDate startDate, @NotNull LocalDate endDate, String reason, String cover) {
    }

    public record Decision(String note) {
    }

    private static final String REQUEST_SQL = """
            SELECT r.id, r.staff_id, s.code AS staff_code, s.name AS staff_name, r.leave_type_id,
                   t.code AS type_code, t.name AS type_name, r.start_date, r.end_date, r.days, r.reason, r.cover,
                   r.status, r.decision_note, rb.full_name AS requested_by_name, r.requested_at,
                   db.full_name AS decided_by_name, r.decided_at
            FROM leave_requests r
            JOIN staff s ON s.id = r.staff_id
            JOIN leave_types t ON t.id = r.leave_type_id
            LEFT JOIN users rb ON rb.id = r.requested_by
            LEFT JOIN users db ON db.id = r.decided_by
            """;

    /**
     * Leave requests in a company, newest first. HR and approvers see everyone's; others see
     * only their own. With from and to, only leave overlapping those dates (who is away).
     */
    @GetMapping("/leave")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public List<Request> list(@RequestParam UUID entityId, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID staffId, @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        UUID only = staffId;
        if (!Hr.has("hr.read") && !Hr.has("leave.approve")) {
            only = Hr.ownStaffId(jdbc, entityId);
            if (only == null) {
                return List.of();
            }
        }
        return jdbc.sql(REQUEST_SQL + """
                WHERE r.legal_entity_id = :entity
                  AND (CAST(:status AS text) IS NULL OR r.status = :status)
                  AND (CAST(:staff AS uuid) IS NULL OR r.staff_id = :staff)
                  AND (CAST(:to AS date) IS NULL OR r.start_date <= :to)
                  AND (CAST(:from AS date) IS NULL OR r.end_date >= :from)
                ORDER BY r.start_date DESC, s.name
                LIMIT 500
                """)
                .param("entity", entityId)
                .param("status", Hr.blankToNull(status))
                .param("staff", only)
                .param("from", from)
                .param("to", to)
                .query(Request.class)
                .list();
    }

    List<Request> requestsOf(UUID staffId, int year) {
        return jdbc.sql(REQUEST_SQL + """
                WHERE r.staff_id = :staff AND extract(year FROM r.start_date) = :year
                ORDER BY r.start_date DESC
                """)
                .param("staff", staffId)
                .param("year", year)
                .query(Request.class)
                .list();
    }

    private Request request(UUID id) {
        return jdbc.sql(REQUEST_SQL + " WHERE r.id = :id").param("id", id).query(Request.class).optional()
                .orElseThrow(() -> Hr.notFound("Leave request"));
    }

    /** How many days a request would take, for the form to show before it is sent. */
    @GetMapping("/leave/days")
    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public Map<String, Object> days(@RequestParam UUID leaveTypeId, @RequestParam LocalDate startDate,
            @RequestParam LocalDate endDate) {
        if (endDate.isBefore(startDate)) {
            return Map.of("days", 0);
        }
        LeaveType t = type(leaveTypeId);
        return Map.of("days", Hr.countDays(startDate, endDate, t.counts().equals("WORKING"), holidaySet(startDate, endDate)));
    }

    @PostMapping("/leave")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public Request create(@Valid @RequestBody LeaveRequest r) {
        entities.require(r.entityId());
        UUID own = Hr.ownStaffId(jdbc, r.entityId());
        UUID staffId = r.staffId() == null ? own : r.staffId();
        if (staffId == null) {
            throw Hr.unprocessable("Your sign-in is not linked to an employee record in this company. Ask HR to link it.");
        }
        if (!staffId.equals(own) && !Hr.has("hr.manage")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only HR can ask for leave on someone else's behalf");
        }
        Person p = person(staffId);
        if (!p.legalEntityId().equals(r.entityId())) {
            throw Hr.unprocessable("That employee works for another company");
        }
        if (!p.isActive()) {
            throw Hr.unprocessable(p.name() + " is no longer active");
        }
        LeaveType t = type(r.leaveTypeId());
        if (!t.isActive()) {
            throw Hr.unprocessable(t.name() + " is no longer offered");
        }
        if (t.gender() != null && p.gender() != null && !t.gender().equals(p.gender())) {
            throw Hr.unprocessable(t.name() + " does not apply to " + p.name());
        }
        if (r.endDate().isBefore(r.startDate())) {
            throw Hr.unprocessable("The leave ends before it starts");
        }
        if (r.startDate().getYear() != r.endDate().getYear()) {
            throw Hr.unprocessable("Split leave that crosses the new year into two requests, one for each year");
        }
        if (p.hireDate() != null && r.startDate().isBefore(p.hireDate())) {
            throw Hr.unprocessable("The leave starts before " + p.name() + " joined");
        }
        if (p.endDate() != null && r.endDate().isAfter(p.endDate())) {
            throw Hr.unprocessable("The leave runs past " + p.name() + "'s leaving date");
        }
        Integer clash = jdbc.sql("""
                SELECT count(*) FROM leave_requests WHERE staff_id = :staff AND status IN ('SUBMITTED', 'APPROVED')
                  AND start_date <= :end AND end_date >= :start
                """)
                .param("staff", staffId)
                .param("start", r.startDate())
                .param("end", r.endDate())
                .query(Integer.class)
                .single();
        if (clash > 0) {
            throw Hr.unprocessable("This overlaps leave already asked for or approved");
        }
        int days = Hr.countDays(r.startDate(), r.endDate(), t.counts().equals("WORKING"),
                holidaySet(r.startDate(), r.endDate()));
        if (days == 0) {
            throw Hr.unprocessable("Those dates are all weekends or public holidays");
        }
        checkBalance(staffId, t, r.startDate().getYear(), BigDecimal.valueOf(days), null);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO leave_requests (id, tenant_id, legal_entity_id, staff_id, leave_type_id, start_date,
                    end_date, days, reason, cover, requested_by)
                VALUES (:id, :tenant, :entity, :staff, :type, :start, :end, :days, :reason, :cover, :user)
                """)
                .param("id", id)
                .param("tenant", TenantContext.require())
                .param("entity", r.entityId())
                .param("staff", staffId)
                .param("type", t.id())
                .param("start", r.startDate())
                .param("end", r.endDate())
                .param("days", days)
                .param("reason", Hr.blankToNull(r.reason()))
                .param("cover", Hr.blankToNull(r.cover()))
                .param("user", AuthenticatedUser.userId())
                .update();
        return request(id);
    }

    @PostMapping("/leave/{id}/approve")
    @PreAuthorize("hasAuthority('leave.approve')")
    @Transactional
    public Request approve(@PathVariable UUID id, @RequestBody(required = false) Decision d) {
        Request req = pending(id);
        Person p = person(req.staffId());
        if (AuthenticatedUser.userId().equals(p.userId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You cannot approve your own leave");
        }
        checkBalance(req.staffId(), type(req.leaveTypeId()), req.startDate().getYear(), req.days(), req.id());
        decide(id, "APPROVED", d == null ? null : d.note());
        audit.record(AuthenticatedUser.userId(), "LEAVE_APPROVED", "leave_request", id,
                Map.of("staff", p.code(), "days", req.days().toPlainString()));
        return request(id);
    }

    @PostMapping("/leave/{id}/reject")
    @PreAuthorize("hasAuthority('leave.approve')")
    @Transactional
    public Request reject(@PathVariable UUID id, @RequestBody Decision d) {
        Request req = pending(id);
        if (d == null || Hr.blankToNull(d.note()) == null) {
            throw Hr.unprocessable("Say why the leave is turned down");
        }
        if (AuthenticatedUser.userId().equals(person(req.staffId()).userId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You cannot decide your own leave");
        }
        decide(id, "REJECTED", d.note());
        return request(id);
    }

    /**
     * Withdraws a request. The person can cancel their own while it waits or before approved
     * leave starts; HR can cancel any (for example someone called back from leave).
     */
    @PostMapping("/leave/{id}/cancel")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public Request cancel(@PathVariable UUID id, @RequestBody(required = false) Decision d) {
        Request req = request(id);
        boolean hr = Hr.has("hr.manage");
        boolean mine = AuthenticatedUser.userId().equals(person(req.staffId()).userId());
        if (!hr && !mine) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only cancel your own leave");
        }
        if (!req.status().equals("SUBMITTED") && !req.status().equals("APPROVED")) {
            throw Hr.unprocessable("This request is already " + req.status().toLowerCase());
        }
        if (req.status().equals("APPROVED") && !hr && !req.startDate().isAfter(LocalDate.now())) {
            throw Hr.unprocessable("This leave has started; ask HR to change it");
        }
        decide(id, "CANCELLED", d == null ? null : d.note());
        return request(id);
    }

    private Request pending(UUID id) {
        Request req = request(id);
        if (!req.status().equals("SUBMITTED")) {
            throw Hr.unprocessable("This request is already " + req.status().toLowerCase());
        }
        return req;
    }

    private void decide(UUID id, String status, String note) {
        jdbc.sql("""
                UPDATE leave_requests SET status = :status, decision_note = :note, decided_by = :user,
                       decided_at = now()
                WHERE id = :id
                """)
                .param("id", id)
                .param("status", status)
                .param("note", Hr.blankToNull(note))
                .param("user", AuthenticatedUser.userId())
                .update();
    }

    private void checkBalance(UUID staffId, LeaveType t, int year, BigDecimal days, UUID except) {
        if (t.daysPerYear() == null) {
            return;
        }
        Balance b = balances(staffId, year).stream().filter(x -> x.leaveTypeId().equals(t.id())).findFirst().orElse(null);
        if (b == null || b.available() == null) {
            return;
        }
        BigDecimal available = b.available();
        if (except != null) {
            // The request being approved is counted as pending; don't count it against itself.
            available = available.add(jdbc.sql("SELECT days FROM leave_requests WHERE id = :id AND status = 'SUBMITTED'")
                    .param("id", except).query(BigDecimal.class).optional().orElse(BigDecimal.ZERO));
        }
        if (days.compareTo(available) > 0) {
            throw Hr.unprocessable("Only " + available.stripTrailingZeros().toPlainString() + " days of "
                    + t.name().toLowerCase() + " are left for " + year + ", and this asks for "
                    + days.stripTrailingZeros().toPlainString());
        }
    }

    // -----------------------------------------------------------------------------
    // Balances
    // -----------------------------------------------------------------------------

    record Person(UUID id, UUID legalEntityId, String code, String name, String gender, LocalDate hireDate,
            LocalDate endDate, UUID userId, boolean isActive) {
    }

    private Person person(UUID id) {
        return jdbc.sql("""
                SELECT id, legal_entity_id, code, name, gender, hire_date, end_date, user_id, is_active
                FROM staff WHERE id = :id
                """)
                .param("id", id)
                .query(Person.class)
                .optional()
                .orElseThrow(() -> Hr.notFound("Employee"));
    }

    /**
     * A person's position on one leave type for a year. Remaining is what is left after
     * approved leave; available also takes off requests still waiting. Types without a yearly
     * entitlement show only what was taken.
     */
    public record Balance(UUID leaveTypeId, String code, String name, BigDecimal entitlement, BigDecimal carriedForward,
            BigDecimal adjustments, BigDecimal taken, BigDecimal pending, BigDecimal remaining, BigDecimal available) {
    }

    private record Used(UUID leaveTypeId, int year, BigDecimal taken, BigDecimal pending, BigDecimal adjusted) {
    }

    List<Balance> balances(UUID staffId, int year) {
        Person p = person(staffId);
        List<Used> used = jdbc.sql("""
                SELECT leave_type_id, yr AS year, sum(taken) AS taken, sum(pending) AS pending, sum(adjusted) AS adjusted
                FROM (
                    SELECT leave_type_id, extract(year FROM start_date)::int AS yr,
                           CASE WHEN status = 'APPROVED' THEN days ELSE 0 END AS taken,
                           CASE WHEN status = 'SUBMITTED' THEN days ELSE 0 END AS pending, 0 AS adjusted
                    FROM leave_requests WHERE staff_id = :staff AND status IN ('APPROVED', 'SUBMITTED')
                    UNION ALL
                    SELECT leave_type_id, leave_year, 0, 0, days FROM leave_adjustments WHERE staff_id = :staff
                ) x
                WHERE yr IN (:year, :year - 1)
                GROUP BY leave_type_id, yr
                """)
                .param("staff", staffId)
                .param("year", year)
                .query(Used.class)
                .list();
        List<Balance> out = new ArrayList<>();
        for (LeaveType t : types()) {
            if (t.gender() != null && p.gender() != null && !t.gender().equals(p.gender())) {
                continue;
            }
            Used now = find(used, t.id(), year);
            Used before = find(used, t.id(), year - 1);
            if (!t.isActive() && now.taken().signum() == 0 && now.pending().signum() == 0) {
                continue;
            }
            if (t.daysPerYear() == null) {
                out.add(new Balance(t.id(), t.code(), t.name(), null, null, now.adjusted(), now.taken(), now.pending(),
                        null, null));
                continue;
            }
            BigDecimal entitlement = entitlement(t, p, year);
            BigDecimal carried = BigDecimal.ZERO;
            if (t.carryForward().signum() > 0 && (p.hireDate() == null || p.hireDate().getYear() < year)) {
                BigDecimal left = entitlement(t, p, year - 1).add(before.adjusted()).subtract(before.taken());
                carried = left.max(BigDecimal.ZERO).min(t.carryForward());
            }
            BigDecimal remaining = entitlement.add(carried).add(now.adjusted()).subtract(now.taken());
            out.add(new Balance(t.id(), t.code(), t.name(), entitlement, carried, now.adjusted(), now.taken(),
                    now.pending(), remaining, remaining.subtract(now.pending())));
        }
        return out;
    }

    private static Used find(List<Used> used, UUID type, int year) {
        return used.stream().filter(u -> u.leaveTypeId().equals(type) && u.year() == year).findFirst()
                .orElse(new Used(type, year, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));
    }

    /**
     * The year's entitlement. Pro-rated types count the months of the year the person is
     * employed (a part month counts), rounded down to the half day.
     */
    static BigDecimal entitlement(LeaveType t, Person p, int year) {
        if (!t.proRata()) {
            return t.daysPerYear();
        }
        LocalDate from = LocalDate.of(year, 1, 1);
        LocalDate to = LocalDate.of(year, 12, 31);
        if (p.hireDate() != null && p.hireDate().isAfter(from)) {
            from = p.hireDate();
        }
        if (p.endDate() != null && p.endDate().isBefore(to)) {
            to = p.endDate();
        }
        if (from.isAfter(to)) {
            return BigDecimal.ZERO;
        }
        int months = to.getMonthValue() - from.getMonthValue() + 1;
        if (months >= 12) {
            return t.daysPerYear();
        }
        BigDecimal halves = t.daysPerYear().multiply(BigDecimal.valueOf(months * 2L))
                .divide(BigDecimal.valueOf(12), 0, RoundingMode.FLOOR);
        return halves.divide(BigDecimal.valueOf(2), 1, RoundingMode.UNNECESSARY);
    }

    public record Adjustment(UUID id, UUID leaveTypeId, String typeName, int leaveYear, BigDecimal days, String reason,
            String createdByName, OffsetDateTime createdAt) {
    }

    public record AdjustmentRequest(@NotNull UUID leaveTypeId, @NotNull Integer leaveYear, @NotNull BigDecimal days,
            @NotBlank String reason) {
    }

    @GetMapping("/employees/{id}/leave-adjustments")
    @PreAuthorize("hasAuthority('hr.read')")
    @Transactional(readOnly = true)
    public List<Adjustment> adjustments(@PathVariable UUID id) {
        return jdbc.sql("""
                SELECT a.id, a.leave_type_id, t.name AS type_name, a.leave_year, a.days, a.reason,
                       u.full_name AS created_by_name, a.created_at
                FROM leave_adjustments a JOIN leave_types t ON t.id = a.leave_type_id
                LEFT JOIN users u ON u.id = a.created_by
                WHERE a.staff_id = :staff ORDER BY a.leave_year DESC, a.created_at DESC
                """)
                .param("staff", id)
                .query(Adjustment.class)
                .list();
    }

    /** Opening balances and corrections, e.g. 6.5 days of annual leave brought over from the old system. */
    @PostMapping("/employees/{id}/leave-adjustments")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public List<Adjustment> adjust(@PathVariable UUID id, @Valid @RequestBody AdjustmentRequest r) {
        Person p = person(id);
        if (r.days().signum() == 0 || r.days().abs().compareTo(BigDecimal.valueOf(366)) > 0) {
            throw Hr.unprocessable("Adjust by a number of days other than 0");
        }
        if (r.days().multiply(BigDecimal.valueOf(2)).stripTrailingZeros().scale() > 0) {
            throw Hr.unprocessable("Adjust in whole or half days");
        }
        type(r.leaveTypeId());
        jdbc.sql("""
                INSERT INTO leave_adjustments (tenant_id, legal_entity_id, staff_id, leave_type_id, leave_year, days,
                    reason, created_by)
                VALUES (:tenant, :entity, :staff, :type, :year, :days, :reason, :user)
                """)
                .param("tenant", TenantContext.require())
                .param("entity", p.legalEntityId())
                .param("staff", id)
                .param("type", r.leaveTypeId())
                .param("year", r.leaveYear())
                .param("days", r.days())
                .param("reason", r.reason().trim())
                .param("user", AuthenticatedUser.userId())
                .update();
        return adjustments(id);
    }

    @DeleteMapping("/employees/{id}/leave-adjustments/{adjustmentId}")
    @PreAuthorize("hasAuthority('hr.manage')")
    @Transactional
    public List<Adjustment> deleteAdjustment(@PathVariable UUID id, @PathVariable UUID adjustmentId) {
        jdbc.sql("DELETE FROM leave_adjustments WHERE id = :id AND staff_id = :staff")
                .param("id", adjustmentId)
                .param("staff", id)
                .update();
        return adjustments(id);
    }
}
