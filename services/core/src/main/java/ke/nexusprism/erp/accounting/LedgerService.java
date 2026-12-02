package ke.nexusprism.erp.accounting;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import ke.nexusprism.erp.entities.LegalEntityRepository;
import ke.nexusprism.erp.security.AuthenticatedUser;
import ke.nexusprism.erp.tenancy.TenantContext;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The only way anything is written to the general ledger. Sales, purchasing and
 * intercompany documents all post through here, inside their own transaction.
 *
 * <p>The checks here give clear error messages; the database enforces the same rules
 * (balanced entries, lock dates, accounts of the same company) as a backstop.
 */
@Service
public class LedgerService {

    private final JdbcClient jdbc;
    private final SequenceService sequences;
    private final AccountRepository accounts;
    private final LegalEntityRepository entities;

    public LedgerService(JdbcClient jdbc, SequenceService sequences, AccountRepository accounts,
            LegalEntityRepository entities) {
        this.jdbc = jdbc;
        this.sequences = sequences;
        this.accounts = accounts;
        this.entities = entities;
    }

    public PostedEntry post(JournalDraft draft) {
        var entity = entities.require(draft.entityId());
        if (draft.date() == null) {
            throw unprocessable("An entry date is required");
        }
        if (entity.booksLockedUntil() != null && !draft.date().isAfter(entity.booksLockedUntil())) {
            throw unprocessable("Books for " + entity.code() + " are locked up to " + entity.booksLockedUntil());
        }

        List<DraftLine> lines = new ArrayList<>();
        BigDecimal debits = Money.ZERO;
        BigDecimal credits = Money.ZERO;
        for (DraftLine line : draft.lines()) {
            BigDecimal debit = Money.of(line.debit());
            BigDecimal credit = Money.of(line.credit());
            if (debit.signum() < 0 || credit.signum() < 0) {
                throw unprocessable("Debits and credits cannot be negative");
            }
            if (debit.signum() > 0 && credit.signum() > 0) {
                throw unprocessable("A line cannot have both a debit and a credit");
            }
            if (debit.signum() == 0 && credit.signum() == 0) {
                continue; // automatic postings may produce empty lines, such as zero VAT
            }
            accounts.requireActiveInEntity(line.accountId(), draft.entityId());
            lines.add(new DraftLine(line.accountId(), line.businessLineId(), line.description(), debit, credit));
            debits = debits.add(debit);
            credits = credits.add(credit);
        }
        if (lines.size() < 2) {
            throw unprocessable("A journal entry needs at least two non-zero lines");
        }
        if (debits.compareTo(credits) != 0) {
            throw unprocessable("Debits (" + debits + ") and credits (" + credits + ") must be equal");
        }

        UUID tenant = TenantContext.require();
        String number = sequences.next(draft.entityId(), "JE");
        UUID entryId = jdbc.sql("""
                INSERT INTO journal_entries (tenant_id, legal_entity_id, number, entry_date, memo, source_type,
                                             source_id, reversal_of, created_by)
                VALUES (:tenant, :entity, :number, :date, :memo, :sourceType, :sourceId, :reversalOf, :user)
                RETURNING id
                """)
                .param("tenant", tenant)
                .param("entity", draft.entityId())
                .param("number", number)
                .param("date", draft.date())
                .param("memo", draft.memo())
                .param("sourceType", draft.sourceType())
                .param("sourceId", draft.sourceId())
                .param("reversalOf", draft.reversalOf())
                .param("user", AuthenticatedUser.userIdOrNull())
                .query(UUID.class)
                .single();

        short lineNo = 1;
        for (DraftLine line : lines) {
            jdbc.sql("""
                    INSERT INTO journal_lines (tenant_id, legal_entity_id, entry_id, line_no, account_id,
                                               business_line_id, description, debit, credit)
                    VALUES (:tenant, :entity, :entry, :lineNo, :account, :businessLine, :description, :debit, :credit)
                    """)
                    .param("tenant", tenant)
                    .param("entity", draft.entityId())
                    .param("entry", entryId)
                    .param("lineNo", lineNo++)
                    .param("account", line.accountId())
                    .param("businessLine", line.businessLineId())
                    .param("description", line.description())
                    .param("debit", line.debit())
                    .param("credit", line.credit())
                    .update();
        }
        return new PostedEntry(entryId, number, debits);
    }

    /** Posts the mirror image of an entry, dated {@code date}. */
    public PostedEntry reverse(UUID entryId, LocalDate date, String memo) {
        var original = jdbc.sql("SELECT legal_entity_id, number FROM journal_entries WHERE id = :id")
                .param("id", entryId)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)})
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Journal entry not found"));
        boolean alreadyReversed = jdbc.sql("SELECT count(*) FROM journal_entries WHERE reversal_of = :id")
                .param("id", entryId).query(Long.class).single() > 0;
        if (alreadyReversed) {
            throw new ApiException(HttpStatus.CONFLICT, "Journal entry " + original[1] + " has already been reversed");
        }
        List<DraftLine> lines = jdbc.sql("""
                SELECT account_id, business_line_id, description, debit, credit
                FROM journal_lines WHERE entry_id = :id ORDER BY line_no
                """)
                .param("id", entryId)
                .query((rs, n) -> new DraftLine(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getBigDecimal(5), rs.getBigDecimal(4)))
                .list();
        return post(new JournalDraft((UUID) original[0], date,
                memo != null && !memo.isBlank() ? memo : "Reversal of " + original[1],
                "REVERSAL", null, entryId, lines));
    }

    private static ApiException unprocessable(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }

    public record JournalDraft(UUID entityId, LocalDate date, String memo, String sourceType, UUID sourceId,
            UUID reversalOf, List<DraftLine> lines) {
    }

    public record DraftLine(UUID accountId, UUID businessLineId, String description, BigDecimal debit,
            BigDecimal credit) {

        public static DraftLine debit(UUID accountId, UUID businessLineId, String description, BigDecimal amount) {
            return new DraftLine(accountId, businessLineId, description, amount, Money.ZERO);
        }

        public static DraftLine credit(UUID accountId, UUID businessLineId, String description, BigDecimal amount) {
            return new DraftLine(accountId, businessLineId, description, Money.ZERO, amount);
        }
    }

    public record PostedEntry(UUID id, String number, BigDecimal total) {
    }
}
