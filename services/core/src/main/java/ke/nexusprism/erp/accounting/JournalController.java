package ke.nexusprism.erp.accounting;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ke.nexusprism.erp.audit.AuditService;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounting/journals")
public class JournalController {

    private final LedgerService ledger;
    private final LegalEntityRepository entities;
    private final JdbcClient jdbc;
    private final AuditService audit;

    public JournalController(LedgerService ledger, LegalEntityRepository entities, JdbcClient jdbc, AuditService audit) {
        this.ledger = ledger;
        this.entities = entities;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('accounting.read')")
    @Transactional(readOnly = true)
    public List<EntrySummary> list(@RequestParam UUID entityId,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(defaultValue = "200") int limit) {
        entities.require(entityId);
        return jdbc.sql("""
                SELECT e.id, e.number, e.entry_date, e.memo, e.source_type, e.source_id, e.reversal_of,
                       (SELECT r.number FROM journal_entries r WHERE r.reversal_of = e.id) AS reversed_by,
                       (SELECT sum(l.debit) FROM journal_lines l WHERE l.entry_id = e.id) AS total,
                       e.created_at
                FROM journal_entries e
                WHERE e.legal_entity_id = :entity
                  AND (CAST(:from AS date) IS NULL OR e.entry_date >= :from)
                  AND (CAST(:to AS date) IS NULL OR e.entry_date <= :to)
                ORDER BY e.entry_date DESC, e.number DESC
                LIMIT :limit
                """)
                .param("entity", entityId)
                .param("from", from)
                .param("to", to)
                .param("limit", Math.min(Math.max(limit, 1), 1000))
                .query(EntrySummary.class)
                .list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('accounting.read')")
    @Transactional(readOnly = true)
    public EntryDetail get(@PathVariable UUID id) {
        EntrySummary entry = jdbc.sql("""
                SELECT e.id, e.number, e.entry_date, e.memo, e.source_type, e.source_id, e.reversal_of,
                       (SELECT r.number FROM journal_entries r WHERE r.reversal_of = e.id) AS reversed_by,
                       (SELECT sum(l.debit) FROM journal_lines l WHERE l.entry_id = e.id) AS total,
                       e.created_at
                FROM journal_entries e WHERE e.id = :id
                """)
                .param("id", id)
                .query(EntrySummary.class)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Journal entry not found"));
        List<LineDetail> lines = jdbc.sql("""
                SELECT l.line_no, l.account_id, a.code AS account_code, a.name AS account_name,
                       b.code AS business_line_code, l.description, l.debit, l.credit
                FROM journal_lines l
                JOIN accounts a ON a.id = l.account_id
                LEFT JOIN business_lines b ON b.id = l.business_line_id
                WHERE l.entry_id = :id ORDER BY l.line_no
                """)
                .param("id", id)
                .query(LineDetail.class)
                .list();
        return new EntryDetail(entry, lines);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('accounting.post')")
    @Transactional
    public EntryDetail post(@Valid @RequestBody ManualEntry request) {
        var posted = ledger.post(new LedgerService.JournalDraft(request.entityId(), request.date(), request.memo(),
                "MANUAL", null, null,
                request.lines().stream()
                        .map(l -> new LedgerService.DraftLine(l.accountId(), l.businessLineId(), l.description(),
                                l.debit(), l.credit()))
                        .toList()));
        audit.record(AuthenticatedUser.userId(), "JOURNAL_POSTED", "journal_entry", posted.id(),
                Map.of("number", posted.number(), "total", posted.total().toPlainString()));
        return get(posted.id());
    }

    /** Reverses a manual entry. Entries made by documents are reversed through those documents. */
    @PostMapping("/{id}/reverse")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('accounting.post')")
    @Transactional
    public EntryDetail reverse(@PathVariable UUID id, @RequestBody(required = false) Reversal request) {
        EntryDetail original = get(id);
        if (!"MANUAL".equals(original.entry().sourceType())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                    "Only manual entries can be reversed here; " + original.entry().sourceType()
                            + " entries are corrected through their document");
        }
        LocalDate date = request != null && request.date() != null ? request.date() : original.entry().entryDate();
        var posted = ledger.reverse(id, date, request == null ? null : request.memo());
        audit.record(AuthenticatedUser.userId(), "JOURNAL_REVERSED", "journal_entry", id,
                Map.of("number", original.entry().number(), "reversal", posted.number()));
        return get(posted.id());
    }

    public record ManualEntry(@NotNull UUID entityId, @NotNull LocalDate date, @NotBlank String memo,
            @NotEmpty List<@Valid ManualLine> lines) {
    }

    public record ManualLine(@NotNull UUID accountId, UUID businessLineId, String description, BigDecimal debit,
            BigDecimal credit) {
    }

    public record Reversal(LocalDate date, String memo) {
    }

    public record EntrySummary(UUID id, String number, LocalDate entryDate, String memo, String sourceType,
            UUID sourceId, UUID reversalOf, String reversedBy, BigDecimal total, OffsetDateTime createdAt) {
    }

    public record LineDetail(int lineNo, UUID accountId, String accountCode, String accountName,
            String businessLineCode, String description, BigDecimal debit, BigDecimal credit) {
    }

    public record EntryDetail(EntrySummary entry, List<LineDetail> lines) {
    }
}
