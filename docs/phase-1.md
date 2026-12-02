# Phase 1: sell, buy, account

Phase 1 adds the daily money flow: accounting, sales, purchasing, KRA eTIMS and
intercompany trading between the group's companies. This page describes what each part
does and the rules it enforces. Endpoints are under `/api/v1`.

## Accounting core

Each legal entity keeps its own books.

- **Chart of accounts.** Every new company gets a default Kenyan chart (47 accounts) from
  the database function `seed_default_chart`. Accounts marked with a `system_key` (`AR`,
  `AP`, `VAT_OUTPUT`, `VAT_INPUT`, `IC_RECEIVABLE`, `IC_PAYABLE`, `SALES`, `BANK`, ...) are
  the ones automatic postings use. Accounts can be added and deactivated, not deleted.
- **Business lines.** A group-wide, configurable dimension on every journal line
  (structured cabling, data centre, weighing systems, software, support, administration
  to start with). Profit and loss can be split by business line.
- **Journals.** `LedgerService` is the only writer to the ledger; sales, purchasing and
  intercompany documents post through it. Entries are numbered per company (`JE-000001`).
  Manual entries can be reversed once; document entries are corrected through their
  documents.
- **Lock date.** Each company has a "books locked up to" date. Nothing dated on or
  before it can be posted.

The database enforces the core rules as well, so a bug in application code cannot break
the books:

| Rule | How |
|---|---|
| Every entry balances and has at least two lines | Deferred constraint trigger `journal_entry_balanced`, checked at commit |
| Nothing is posted into a locked period | Trigger `journal_entry_lock` |
| A line's account belongs to the entry's company | Composite foreign key `(tenant_id, legal_entity_id, account_id)` |
| Posted journals are never edited or deleted | The app role has only `SELECT, INSERT` on the journal tables |
| An entry is reversed at most once | Unique index on `reversal_of` |

| Method | Path | Permission |
|---|---|---|
| GET / POST | `/accounting/accounts?entityId=` | `accounting.read` / `accounting.manage` |
| PUT | `/accounting/accounts/{id}` | `accounting.manage` |
| GET / POST | `/accounting/business-lines` | `accounting.read` / `accounting.manage` |
| PUT | `/accounting/lock-date` | `accounting.manage` |
| GET / POST | `/accounting/journals?entityId=&from=&to=` | `accounting.read` / `accounting.post` |
| GET | `/accounting/journals/{id}` | `accounting.read` |
| POST | `/accounting/journals/{id}/reverse` | `accounting.post` |
| GET | `/accounting/reports/trial-balance?entityId=&asOf=` | `accounting.read` |
| GET | `/accounting/reports/profit-and-loss?entityId=&from=&to=` | `accounting.read` |
| GET | `/accounting/reports/account-ledger?accountId=&from=&to=` | `accounting.read` |

### Upgrading an existing deployment

Migration `V2` gives every existing company the default chart and every tenant the
default business lines, and adds the new permissions to the built-in `ADMIN` and
`VIEWER` roles. Permissions travel in the sign-in token, so users must **sign out and in
again** after the upgrade to see the new sections.
