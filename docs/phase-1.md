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

## Sales and receivables

- **Customers** are shared by every company in the group, with KRA PIN, default
  currency and payment terms. A customer can represent another company of the group
  (`internalEntityId`), which makes its invoices intercompany.
- **Quotations** (`QUO-`) can be edited while draft or sent, marked accepted or declined,
  and turned into a draft invoice.
- **Invoices** start as drafts (`DRAFT-xxxx`), get their number (`INV-`) when posted, and
  cannot change afterwards; the database refuses edits to a posted invoice or its lines.
  Posting debits trade receivables (or *due from group companies*), credits income per
  line with its business line, and credits VAT output.
- **Tax codes** are the KRA eTIMS tax types: A exempt, B 16%, C zero-rated, D non-VAT,
  E 8%. VAT is rounded per line.
- **Credit notes** (`CRN-`) credit a posted invoice in full or in part, up to its unpaid
  balance, and reverse the income and VAT.
- **Receipts** (`RCT-`) are allocated to one or more open invoices. Withholding VAT and
  withholding income tax deducted by the customer settle the invoice too and are held as
  receivables from KRA.
- **Foreign currency.** Documents carry a currency and a rate to the company's base
  currency. Each receipt clears the receivable at the invoice's own rate, worked out as a
  difference of rounded running totals so an invoice paid in parts clears to exactly
  zero; the difference from the receipt's rate is booked as an exchange gain or loss.
- **Receivables ageing** by days past due, in base currency.

| Method | Path | Permission |
|---|---|---|
| GET / POST | `/sales/customers` | `sales.read` / `sales.manage` |
| PUT | `/sales/customers/{id}` | `sales.manage` |
| GET / POST | `/sales/quotations?entityId=` | `sales.read` / `sales.manage` |
| PUT | `/sales/quotations/{id}` | `sales.manage` |
| POST | `/sales/quotations/{id}/status`, `/sales/quotations/{id}/invoice` | `sales.manage` |
| GET / POST | `/sales/invoices?entityId=&customerId=&status=&openOnly=` | `sales.read` / `sales.manage` |
| PUT | `/sales/invoices/{id}` (drafts) | `sales.manage` |
| POST | `/sales/invoices/{id}/post`, `/sales/invoices/{id}/credit-note` | `sales.post` |
| POST | `/sales/invoices/{id}/cancel` (drafts) | `sales.manage` |
| GET / POST | `/sales/receipts?entityId=` | `sales.read` / `sales.post` |
| GET | `/sales/reports/ar-aging?entityId=&asOf=` | `sales.read` |

## Purchasing and payables

- **Suppliers** are shared by the group, with KRA PIN, currency, payment terms and bank or
  M-PESA payment details. A supplier can represent another group company.
- **Purchase orders** (`PO-`) are edited as drafts and need `purchasing.approve` to be
  approved; the approver and time are recorded. Approved orders are billed, and close by
  themselves once posted bills cover their total. Unbilled orders can be cancelled.
- **Supplier bills** record the supplier's own invoice number (a duplicate for the same
  supplier and company is refused), are drafts until posted (`BILL-`), and are then
  frozen by the database. Posting debits each line's expense or asset account with its
  business line, debits VAT input, and credits trade payables (or *due to group
  companies*).
- **Payments** (`PAY-`) are allocated to open bills. VAT and income tax withheld from the
  supplier settle the bill and are booked as liabilities to KRA. Foreign-currency bills
  clear at their own rate, with the exchange difference booked.
- **Payables ageing** by days past due.

| Method | Path | Permission |
|---|---|---|
| GET / POST | `/purchasing/suppliers` | `purchasing.read` / `purchasing.manage` |
| PUT | `/purchasing/suppliers/{id}` | `purchasing.manage` |
| GET / POST | `/purchasing/orders?entityId=&status=` | `purchasing.read` / `purchasing.manage` |
| PUT | `/purchasing/orders/{id}` (drafts) | `purchasing.manage` |
| POST | `/purchasing/orders/{id}/approve` | `purchasing.approve` |
| POST | `/purchasing/orders/{id}/status`, `/purchasing/orders/{id}/bill` | `purchasing.manage` |
| GET / POST | `/purchasing/bills?entityId=&supplierId=&status=&openOnly=` | `purchasing.read` / `purchasing.manage` |
| PUT | `/purchasing/bills/{id}` (drafts) | `purchasing.manage` |
| POST | `/purchasing/bills/{id}/post` | `purchasing.post` |
| POST | `/purchasing/bills/{id}/cancel` (drafts) | `purchasing.manage` |
| GET / POST | `/purchasing/payments?entityId=` | `purchasing.read` / `purchasing.post` |
| GET | `/purchasing/reports/ap-aging?entityId=&asOf=` | `purchasing.read` |

Not yet included: goods received notes and three-way matching, which come with
inventory in Phase 2, and supplier credit notes.

## KRA eTIMS

Every posted sales invoice and credit note of a company with eTIMS switched on is sent to
KRA. Each company has its own connection (**Sales → KRA eTIMS → Connection settings**,
permission `etims.manage`), with three modes:

- **Off**: nothing is sent.
- **Simulator**: a local stand-in signs invoices, so staff can train and demo without a KRA
  device. Receipts are labelled "simulated" everywhere they appear.
- **Live (OSCU)**: invoices go to the company's Online Sales Control Unit at the configured
  address, using the branch ID and the communication key KRA issued when the device was
  initialised. The key is stored but never returned by the API.

How submission works:

- Posting queues a submission in the same transaction, with the next eTIMS invoice number
  for the company. The request is sent only after the posting commits, so a KRA outage
  never blocks invoicing.
- Amounts go to KRA in Kenya shillings, split by tax code A–E. Credit notes are sent as
  refunds that reference the original invoice's eTIMS number.
- The signed result (receipt number, signature, control unit ID, internal data) is stored
  and shown on the invoice with a KRA verification link. A signed submission cannot change.
- Failures keep KRA's error, are listed under **KRA eTIMS** with a filter, and can be sent
  again by anyone with `sales.post`.

| Method | Path | Permission |
|---|---|---|
| GET / PUT | `/etims/settings?entityId=` | `sales.read` / `etims.manage` |
| GET | `/etims/submissions?entityId=&status=` | `sales.read` |
| GET | `/etims/invoices/{invoiceId}` | `sales.read` |
| POST | `/etims/submissions/{id}/send` | `sales.post` |

Before going live: the OSCU client follows KRA's published `saveTrnsSalesOsdc` format but
has only been tested against a local stub, not the KRA sandbox. Device initialisation
(which issues the communication key), item registration and stock messages are done
outside the ERP for now, and the default item class, packaging and unit codes should be
checked against KRA's code tables for each company's goods and services.

## Intercompany

Pollux and Millenium trade with each other, so each company is set up as a customer and a
supplier of the group (**Group → Link group companies**, or link an existing customer or
supplier record to a company). With the link in place:

- **Invoices**: an invoice to a group company posts to "Due from group companies" (1150)
  and intercompany revenue (4900) instead of trade receivables and sales. It still goes to
  KRA eTIMS like any other invoice.
- **Matching bills**: posting it creates a draft bill in the buyer's books, from the
  seller, with the same lines, amounts, currency and due date, linked to the invoice. The
  buyer chooses expense or asset accounts and posts it to "Due to group companies" (2050)
  and intercompany charges (6900) by default. A linked bill cannot be posted if its total
  or currency no longer match the invoice. A cancelled matching bill can be created again
  from the reconciliation.
- **Credit notes**: crediting a group invoice credits the buyer's posted bill in the same
  transaction, reversing VAT input and the bill's accounts in proportion. The credit note
  is refused while the buyer's bill is still a draft, or if the buyer has already paid more
  than the credit leaves.
- **Settlement**: the buyer records an ordinary supplier payment and the seller an ordinary
  receipt.
- **Reconciliation** (**Group**): per pair of companies and currency, what the seller says
  is owed against what the buyer says it owes, and the documents behind any difference:
  invoices with no bill or an unposted bill, payments recorded on one side only, and bills
  keyed in by hand from a group company.

| Method | Path | Permission |
|---|---|---|
| GET | `/intercompany/companies` | `sales.read`, `purchasing.read` or `accounting.read` |
| POST | `/intercompany/setup` | `sales.manage` and `purchasing.manage` |
| POST | `/intercompany/invoices/{invoiceId}/bill` | `purchasing.manage` |
| GET | `/intercompany/reconciliation` | `accounting.read` |

Not yet included: consolidated group reports with intercompany eliminations, which need
the balances above by counterparty in the ledger and come with group reporting.

## Company profiles and printable documents

Each company has a profile (Overview → select a company) holding its logo, KRA PIN,
address, phone, email, website and payment details. Users with `entities.manage` can edit
it; anyone signed in can see the logo.

- **Logos** are uploaded as PNG or JPEG (up to 5 MB) and stored in `legal_entity_logos`
  as a JPEG of at most 900 × 400 px, decoded with subsampling so even a large upload uses
  little memory. Demo deployments attach the Pollux and Millenium logos from
  `services/core/src/main/resources/branding/` to the POLLUX and MILLENIUM companies when
  they have none.
- **PDFs** are rendered on the server with OpenPDF at
  `GET /api/v1/documents/{quotations|invoices|receipts|purchase-orders|bills|payments}/{id}.pdf`
  (`?download=true` to save rather than view). Every document carries the issuing
  company's logo and profile. Invoices and credit notes include the KRA eTIMS control unit
  details and, for live OSCU signatures, the verification QR code. Drafts and cancelled
  documents are watermarked.
- In the portal, quotations, invoices, purchase orders and bills have **View PDF**,
  **Download** and **Print** buttons in their detail panel; receipts and supplier payments
  have them in each row.
- PDFs use the built-in PDF fonts and embed the stored JPEG as it is, so a document takes a
  few hundred kilobytes of memory to produce, which suits the 512 MB free tier.

## Business lines on documents

Quotations, invoices, credit notes, receipts, purchase orders, bills and payments each name
the business line they belong to (migration V8). The business line is printed on the PDF
beside the dates. Document lines without their own business line take the document's, so
journal lines, and with them the profit and loss, follow the document; a line can still be
given a different business line, such as a support line on a software invoice.

- Receipts and payments take the business line of the invoices or bills they settle when
  those share one, unless another is chosen.
- Lists of every document, receivables and payables ageing, and the profit and loss filter
  by business line (`businessLineId`).
- Business lines can be renamed or switched off under Accounting > Settings
  (`PUT /api/v1/accounting/business-lines/{id}`). A switched-off line cannot be chosen.
- Documents that existed before V8 take a business line where all their lines shared one.
- V9 adds *Hardware and equipment supply* (`HARDWARE`) for hardware sold on its own or as
  extra purchases in a project: servers, scales, laptops and tablets, cargo tracking seals,
  warehouse equipment.

## Commissions

People or firms who bring business to the group are **commission agents**. Each agent is
paid through a supplier record, so commission goes through an ordinary supplier bill and
payment, with withholding tax and a payment voucher.

An **agreement** says what an agent earns on one customer's invoices from one company:

| Setting | Choices |
|---|---|
| Basis | A percentage of the invoice before VAT, or a fixed amount per invoice (base currency) |
| Business line | Only invoice lines of one business line count, or all of them |
| Term | `RECURRING`: every invoice while the agreement runs, for as long as the business continues. `ONE_OFF`: once, on a named invoice, on the invoice made from a named quotation, or on the next invoice |
| Due | `INVOICE`: once the invoice is posted. `PAYMENT`: as the customer pays it |

When an invoice is posted, each matching agreement records a commission. What is due is
worked out from the invoice as it stands: a credit note reduces the commission in
proportion, and for agreements due on payment only the share the customer has paid is due.
Invoices already posted inside a new agreement's dates earn commission when it is created.
Ending an agreement stops commission on invoices dated after its end date.

**Paying out** (`POST /api/v1/commissions/payouts`) puts everything due to an agent on one
draft bill from the agent, one line per invoice, charged to account 6320 *Commissions paid*
with each commission's business line. The bill is posted and paid under Purchasing.
Cancelling the draft releases the commission to be billed again.

**Private statements** (`GET /api/v1/documents/commission-statements/{agentId}.pdf?entityId=…`,
optionally `customerId`, `from`, `to`) list each commission with what was earned, paid and
is still owed, the balance owed to the agent, and for ongoing agreements a projection: the
average monthly commission of the last twelve months (or since the agreement began) and
that times twelve. The PDF is marked PRIVATE and needs `commissions.read`.

Commission is internal: it shows on the invoice and quotation screens for people with
`commissions.read`, and never on the customer's PDF. Admins get `commissions.read` and
`commissions.manage`; read-only users get neither. Users must sign in again to pick up the
new permissions.

## Tenders and projects

**Tenders & Projects** follows work from the first sight of an opportunity to support after
handover. Permissions: `projects.read` (admins and read-only users) and `projects.manage`
(admins). Users must sign in again to pick up the new permissions.

### Tenders (`TND-`)

A tender records the buyer (a customer, or just the procuring entity's name until it is
one), the buyer's tender number, closing and site-visit dates, estimated value, our bid,
bid security and its expiry, the business line and, optionally, the quotation that prices
the bid. It moves through these stages, forwards or back, each move kept in its history
with an optional note:

Opportunity identified → Bid / no-bid decision → Tender documents obtained → Site visit and
clarifications → Bid preparation → Bid submitted → Tender opening → Evaluation → Award /
negotiation.

The result is one of:

| Result | What is kept |
|---|---|
| `WON` | Creates the project (origin `TENDER`, stage Design) with the contract value, and moves the tender's quotation onto it as accepted. Needs the buyer as a customer. |
| `LOST` | The stage reached, a reason (price, technical non-compliance, mandatory documents, experience, late submission, bid security, capacity, other), notes on what led to it, the winning bidder and price |
| `NOT_BID` | We decided not to bid, or withdrew: stage reached, reason and notes |
| `CANCELLED` | The buyer cancelled: stage reached, reason and notes |

A lost, not-bid or cancelled tender can be reopened (e.g. re-advertised); a won one cannot.
The tender list shows the win rate of decided tenders, and how many were lost at each stage
and for each reason.

### Projects (`PRJ-`)

| Origin | Starts at | Usual path |
|---|---|---|
| `INTERNAL` company idea | Idea | Idea → Proof of concept → Prototype (bespoke hardware) → Pilot / field trial → Implementation → Handover → Support |
| `CUSTOMER` brought in by a customer | Scoping and proposal | Proposal → Design → Procurement → Implementation → Testing and commissioning → Handover → Support |
| `TENDER` won tender | Design | Design → Procurement → Implementation → Testing and commissioning → Handover → Support |

Any stage can be chosen; the path is what the screen shows. A project is `ACTIVE`,
`ON_HOLD`, `COMPLETED` or `STOPPED`. Stopping keeps the stage reached and needs a reason
(not feasible, funding, customer declined or not secured, lost to a competitor, price,
changed priorities, other) with notes. A project also records its manager, dates, the
date support ends, the amount quoted, the contract value (which may differ) and a cost
budget. A company idea can be changed to a customer job and back; clicking a stage on the
project or tender moves it there.

**Documents.** Quotations, invoices, purchase orders and bills have a *Project* field.
An invoice made from a quotation, a credit note of an invoice and a bill made from a
purchase order take its project automatically. Existing documents, posted ones included,
can be added to a project from the project page or taken off it; the posting is not
changed. A stopped project takes no new documents. The *Reference* field stays free text
for the customer's PO or the buyer's tender number.

**Money** on the project page, in base currency before VAT: quoted (sent, accepted and
invoiced quotations), invoiced (posted invoices less credit notes), costs (posted bills),
on order (approved purchase orders not yet billed), commission earned on the project's
invoices (only for users with `commissions.read`), margin, and budget left after costs and
what is on order.

| Method | Path | Permission |
|---|---|---|
| GET / POST | `/tenders?entityId=&status=&businessLineId=` | `projects.read` / `projects.manage` |
| GET | `/tenders/summary?entityId=&from=&to=` | `projects.read` |
| GET / PUT | `/tenders/{id}` | `projects.read` / `projects.manage` |
| POST | `/tenders/{id}/stage`, `/result`, `/reopen`, `/notes` | `projects.manage` |
| GET / POST | `/projects?entityId=&status=&origin=&customerId=&businessLineId=` | `projects.read` / `projects.manage` |
| GET / PUT | `/projects/{id}` | `projects.read` / `projects.manage` |
| POST | `/projects/{id}/stage`, `/status`, `/notes`, `/documents` | `projects.manage` |
| DELETE | `/projects/{id}/documents/{type}/{documentId}` | `projects.manage` |
