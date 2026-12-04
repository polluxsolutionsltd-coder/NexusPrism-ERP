# Phase 5: engineering and advanced finance

Phase 5 covers product engineering, device events from the product platforms, IFRS 15
revenue deferral, group consolidation, and what is needed to sell the ERP to other firms.
This page grows as each part lands.

## Part 1: products, bills of materials, change orders and firmware

New section **Engineering** (permission `engineering.read`), with three tabs.

**Products and BOMs.** A product is something the company designs: hardware, firmware,
software or a whole system (for example KOIP-WL = controller board + load cells + firmware).
It can be linked to the stock item it is sold and installed as. Its bill of materials is
kept by revision (A, B, C …):

- A line is a part (a stock item) or another product (a sub-assembly), giving a BOM of any
  depth. A firmware line can be pinned to one firmware version. Lines carry a reference
  (e.g. "R1, R4") and notes.
- A product can never end up inside itself, directly or through its sub-assemblies.
- **Cost of one unit** rolls up from the parts: a part costs its average cost in the
  company's stores, or its last receipt price when none is in stock; a sub-assembly costs
  what its released BOM rolls up to. Parts never bought are flagged rather than counted as
  free.
- **All levels and parts needed:** the BOM exploded to every level, and for N units to
  build, each part's total need against stock on hand, with shortages.
- *Used in* lists the products whose BOMs use this one.

**Releasing.** Only one revision is released at a time. A product's first revision is
released directly by someone who approves engineering changes. After that, every change
goes through a change order, so the people affected see and approve it.

**Change orders (ECOs).** Raised from a product page: say what changes and why, the
priority, and what happens to units already built (from the next build, rework stock, or
retrofit units at customers). A new draft revision is started from the released one;
edit its BOM, then submit. The impact view shows each line added, removed or changed,
cost per unit before and after, stock of affected parts, the products that use this one,
and units installed at customers (from the installed base). Someone with approval rights
who did not raise the change approves or rejects it (a reason is needed to reject);
implementing it releases the new revision and supersedes the old one. If another revision
was released in the meantime, implementing is refused and the change must be raised again.

**Firmware releases.** Versions of firmware products, with the Git tag, commit and the
image's SHA-256 checksum. A version needs the commit and checksum before it can be
released, so every unit's firmware traces to its source. A bad version is withdrawn with a
reason; BOMs that pin it are listed and warned.

**Roles.** New permissions `engineering.read`, `engineering.manage` and
`engineering.approve`, and two department roles: **Engineer** (everything but approving)
and **Engineering manager** (also approves changes and releases firmware). Administrators
get all three; the read-only viewer gets read. Products, change orders and firmware
releases take attachments (drawings, Gerbers, test reports).

API: `/api/v1/engineering/products`, `/api/v1/engineering/changes`,
`/api/v1/engineering/firmware`. Database: `V26__engineering.sql`, and `V27` adds the new
roles to existing organisations.

## Part 2: device health and usage from the product platforms

New tab **Service → Device health**. The product platforms (JETTEX, KOIP, ECTS and others)
already collect data from the units in the field; they now send the ERP what it needs.

**Integration keys.** An administrator (permission `integrations.manage`) makes a key for
each platform, for one company, at the foot of the Device health tab. The whole key
(`npk_<10 characters>_<32 characters>`) is shown once; only its SHA-256 hash is kept. A
lost key is revoked and replaced. The list shows when each key was last used and how many
events it sent in the last 7 days.

**Sending events.** `POST /api/v1/ingest/events` with the key in the `X-Api-Key` header and
up to 500 events:

```json
{"events": [
  {"externalId": "jtx-881234", "deviceId": "JTX-00412", "kind": "FAULT", "severity": "CRITICAL",
   "code": "LC3-DRIFT", "message": "Load cell 3 drifting beyond 0.5%", "occurredAt": "2026-12-04T09:12:00+03:00"},
  {"externalId": "jtx-881235", "deviceId": "JTX-00412", "kind": "USAGE", "metric": "weighings", "value": 42,
   "occurredAt": "2026-12-04T10:00:00+03:00"}
]}
```

Kinds are `HEARTBEAT`, `HEALTH`, `FAULT`, `RECOVERY` and `USAGE`; severity is `INFO`
(the default), `WARNING` or `CRITICAL`. `externalId` is the platform's own id for the
event, so an event sent twice is kept once; send it whenever you can. Events from up to 90
days ago are taken. The reply gives each event's outcome: `ACCEPTED`, `DUPLICATE`,
`UNKNOWN_DEVICE` (kept, but no asset has that device id yet) or `REJECTED` with the reason.

**What happens.** Each event is matched to an installed asset by its device id:

- The asset's *last heard from* time and health (healthy, warning or fault) are updated. A
  late event never overwrites a newer health report.
- A `WARNING` or `CRITICAL` fault opens a helpdesk ticket through the channel *Monitoring
  alert*, at critical or normal priority, against the asset's customer and contract, timed
  from when the fault happened. While that ticket is open, further faults are added to it
  (the same fault code within an hour is not repeated) and a recovery is noted on it. A
  person still closes the ticket: a recovery is not a fix.
- A device that has said nothing for 24 hours shows as **silent**.

**Device ids.** Give an asset the id its platform knows it by from the Device health tab
(permission `service.manage`). Devices that have reported but are not on any asset are
listed there; linking one moves its history onto the asset.

**Metered contracts.** A service contract can now name a usage metric (for example
`weighings`), how much the fee includes each period and the price of each unit above that.
Usage from the contract's covered assets is billed after each period ends, in the same
periods as the fee: **Bill ended periods** (permission `sales.manage`) makes one draft
invoice per contract. A period within the allowance is recorded with nothing to bill.
Periods count from the first usage received, and each period is billed once; if its draft
invoice is cancelled, the next run bills it again. Usage that arrives after its period was
billed is not added later.

API: `/api/v1/integrations/keys`, `/api/v1/ingest/events`, `/api/v1/service/devices`
(with `/unknown`, `/events` and `/link`) and `/api/v1/service/usage` (with `/run`).
Database: `V30__device_events.sql`.

## Part 3: IFRS 15 revenue recognition

Revenue is recognised when the customer gets what was promised, not when it is invoiced. New
tab **Accounting → Revenue (IFRS 15)**, and a new system account **2410 Deferred revenue
(contract liabilities)** in every company's chart.

**Service periods on invoice lines.** A sales invoice line can carry the period a service is
delivered over (**Add service periods** under the lines), for example a year of support or a
platform subscription. When the invoice is posted, that line's income goes to deferred
revenue, and a schedule spreads it over the period by days, one slice per calendar month.
Lines without a period are income at once, as before. Service contract billing now puts each
billed period on its line, so fees invoiced in advance are recognised over the period they
cover. Crediting an invoice copies the periods onto the credit note, which reverses the
schedule (anything already recognised is taken back in the next run).

**Revenue arrangements.** For several promises sold for one price (a weighbridge, its
installation and a year of support), create an arrangement with each *performance
obligation* and its standalone selling price, recognised either *when delivered* or *over a
period*. **Activate** shares the price out in proportion to the standalone prices (IFRS 15
relative standalone selling price), and starts the schedules for obligations delivered over
time. **Mark delivered** puts an obligation's share on the day it was delivered. Invoices
for the arrangement (choose it on the invoice; base currency only) go wholly to deferred
revenue, whatever their lines say, since recognition follows delivery. Each arrangement shows
what was invoiced against what was recognised: more invoiced than delivered is a **contract
liability**, more delivered than invoiced a **contract asset**. Only a draft can be edited;
an arrangement with nothing invoiced or recognised can be cancelled.

**Recognition run.** **Run recognition** (permission `accounting.post`) posts every slice due
up to the date: one journal per month, dated the month end (or the run date in the current
month), debiting deferred revenue and crediting the income account and business line of each
line or obligation. A month whose books are locked is posted on the first open day. Running
it again posts nothing twice. The tab shows the ledger balance of deferred revenue, what is
due now, contract assets and liabilities, and what is still to come month by month.

Not covered yet: changes to an active arrangement (contract modifications), variable
consideration, and foreign-currency arrangements.

API: `/api/v1/revenue/arrangements` (with `/activate`, `/cancel` and
`/obligations/{id}/satisfy`), `/api/v1/revenue/schedules`, `/api/v1/revenue/position` and
`/api/v1/revenue/recognise`; sales invoice lines take `serviceFrom` and `serviceTo`, and
invoices `revenueArrangementId`. Database: `V31__revenue_recognition.sql`.

## Part 4: group consolidation

**Accounting → Group consolidation** adds every company in the group together, in the group
currency (the tenant's base currency), for any period: a consolidated profit and loss for the
period and a consolidated balance sheet at its end, with one column per company, a column of
eliminations and the group total. Anyone with `accounting.read` can see it.

**Translation (IAS 21).** A company keeping its books in another currency is translated with
the rates entered under *Translation rates* (permission `accounting.manage`): one unit of its
currency in the group currency, a closing rate and an average rate per period end. The report
uses the latest rates dated on or before its end date, and refuses to run, naming the
currencies, until every foreign company has a rate. Assets and liabilities are translated at
the closing rate, income and expenses at the average rate. On the balance sheet, earnings
before the period are shown at the closing rate and the period's profit at the average rate;
what is left over is the **foreign currency translation reserve**, which grows or shrinks as
rates move.

**Eliminations.** What group companies owe each other (the *due from* and *due to group
companies* accounts) and their trading with each other in the period (intercompany revenue
and charges, plus any other income or expense account used on an invoice to, or a bill from,
a group company, such as a buyer booking a group bill to cost of sales) are taken out. When
the two sides do not agree, for example an invoice the buyer has not booked yet, or
balances translated at different rates, the gap is shown on its own **intercompany
difference** line and flagged, rather than hidden, so the group still balances. The
intercompany reconciliation on the Group tab shows which documents cause it. VAT is
real tax owed and is not eliminated.

Simplifications, for now: the whole group is always consolidated (there is no partial
group, since intercompany balances are not split by counterparty in the ledger); share
capital and earnings brought forward are translated at the closing rate rather than
historical rates; profit left in stock bought from a group company (unrealised profit), and
investments in subsidiaries against their share capital, are not eliminated; there are no
minority interests.

API: `GET /api/v1/accounting/consolidation?from&to`, and `GET`/`PUT
/api/v1/accounting/consolidation/rates` and `DELETE
/api/v1/accounting/consolidation/rates/{currency}/{periodEnd}`. Database:
`V32__consolidation.sql`.

## Part 5: country packs, sales tax

Each company now follows the rules of its own country. A **country pack** says what the
sales tax is called and its rates, what the tax number is called, which tax authority
collects it, which e-invoicing system applies there, and whether the ERP can run payroll
there yet. Packs exist for Kenya, Uganda, Tanzania, Rwanda, Ethiopia, Djibouti and
Somaliland (code `XS`, as Somaliland has no ISO code):

| Country | Tax | Standard | Reduced | Tax number | E-invoicing |
|---|---|---|---|---|---|
| Kenya | VAT | 16% | 8% (petroleum) | KRA PIN | KRA eTIMS, built in |
| Uganda | VAT | 18% | none | TIN | URA EFRIS, outside the ERP |
| Tanzania | VAT | 18% (mainland) | none | TIN | TRA VFD/EFD, outside the ERP |
| Rwanda | VAT | 18% | none | TIN | RRA EBM, outside the ERP |
| Ethiopia | VAT | 15% | none | TIN | none |
| Djibouti | TVA | 10% | none | NIF | none |
| Somaliland | GST | 5% | none | TIN | none |

Document lines keep the same tax codes everywhere (A exempt, B standard, C zero-rated, D
outside the tax, E reduced), so an item is set up once for the whole group and each company
applies its own rate: code B is 16% on a Kenyan invoice and 18% on a Ugandan one. A code the
country does not have, such as E in Uganda, is refused, and the line editor only offers the
codes the company can use. Printed documents use the country's words ("TIN", "TVA"). A
company in a country with no pack yet can still keep books, but only with exempt,
zero-rated and non-taxable lines.

Companies are added from **Overview → Add a company**, choosing the country (which fills in
its usual currency). eTIMS can only be switched on for Kenyan companies, and payroll runs
are refused for companies outside Kenya until their payroll packs are built (part 6).

Rates are as checked in December 2026 and live in `countries/CountryPacks.java`; a change in
the law is a new release. Not covered yet: Tanzania's Zanzibar rate and the planned 16%
rate for electronic payments, Somaliland's announced cut to 2.5%, withholding tax rates
outside Kenya, and connections to EFRIS, VFD/EFD and EBM.

API: `GET /api/v1/country-packs`; each company returned by `/api/v1/legal-entities` carries
its `countryPack`.

## Part 6: country packs, payroll

Payroll now runs for companies in **Uganda, Tanzania, Rwanda and Ethiopia** as well as
Kenya. Kenya keeps its own calculation (PAYE with relief, NSSF tiers, SHIF, housing levy,
NITA and the P10 files). The other countries use a general engine: income tax by monthly
bands, an optional personal relief, and a list of contributions and levies, each with an
employee rate and an employer rate, worked out on gross pay, taxable pay, or net pay after
tax. A contribution can come off pay before tax, have a pay limit, or apply only to
employers with a minimum number of staff.

| Country | Income tax a month | Contributions and levies set up |
|---|---|---|
| Uganda | 0% to 335,000; 20% to 410,000; 25% to 485,000; 30%; 40% above 10m (30% plus the 10% surcharge) | NSSF 5% employee, 10% employer |
| Tanzania | 0% to 270,000; 8% to 520,000; 20% to 760,000; 25% to 1m; 30% | NSSF 10% and 10%, off pay before tax; SDL 3.5% employer (10 or more staff); WCF 0.5% employer |
| Rwanda | 0% to 60,000; 10% to 100,000; 20% to 200,000; 30% | RSSB pension 6% and 6%; maternity 0.3% and 0.3%; occupational hazards 2% employer; CBHI 0.5% of net pay |
| Ethiopia | 0% to 2,000; 15% to 4,000; 20% to 7,000; 25% to 10,000; 30% to 14,000; 35% | Pension 7% employee, 11% employer, on taxable pay |

These were set up from rates published in late 2026 (PwC tax summaries, URA, and other
published guides) and are seeded for every tenant. They are **editable** under People →
Statutory rates when a company in that country is selected: add new rates from the date a
change takes effect, such as Rwanda's pension rising by 2 points each January until 2030.
Have a local adviser check them before the first live run.

Payslips, the run screen and the printed payslip show each country's own contributions. On
approval, employee and employer contributions go to a new **Social security and payroll
levies payable** account (2270), and the employer's part to employer statutory
contributions. The return files are income tax per person, contributions per person, and
the payment list; each authority's own upload template may differ. Tax numbers on
employees are checked against the KRA PIN format for Kenyan companies only.

Not covered yet: Djibouti and Somaliland payroll; Uganda's local service tax; Ethiopia's
pension on basic salary only (mark allowances not taxable, or adjust the base); Tanzania
public-sector PSSSF; non-resident rates; and direct filing with the authorities.

API: `GET`/`POST /api/v1/payroll/country-rates?country=UG`. Payslips carry `countryCode`,
`statutory` (each contribution's base, employee and employer amounts),
`statutoryEmployee` and `statutoryEmployer`. Database: `V33__payroll_country_packs.sql`.

## Part 7: selling to other firms, self-service sign-up

A firm can now create its own workspace from the sign-in page ("Start a free trial"). Sign-up is **off by
default**; turn it on with `NEXUSPRISM_SIGNUP_ENABLED=true`. While it is off, every `/api/v1/signup` endpoint
answers 404 and the link is not shown.

| Setting | Default | Meaning |
|---|---|---|
| `NEXUSPRISM_SIGNUP_ENABLED` | `false` | Open self-service sign-up |
| `NEXUSPRISM_TRIAL_DAYS` | `30` | Length of the free trial |
| `NEXUSPRISM_SIGNUP_RATE` | `5` | Sign-ups allowed per IP address per hour |

What a sign-up creates: a tenant (marked `SELF`, with the contact email and `trial_ends_at`), its first company
with the chosen country pack and currency, the standard chart of accounts and roles, and the person as group
administrator. The person is signed straight in.

Guards, since there is no email verification yet: a per-IP rate limit (429), a hidden honeypot field, reserved
workspace addresses (`admin`, `api`, `www` and similar), a 12-character password with more than letters, a
required terms box, and the operator's ability to suspend.

After sign-up, the Overview shows a **Getting started** checklist (company profile, colleagues, opening balances,
customers, items, first invoice) and the days left in the trial, for people who can manage companies
(`GET /api/v1/onboarding`).

Operators, with the `X-Platform-Admin-Key` header:

- `GET /api/v1/platform/tenants` lists every workspace with its source, trial end, users, companies and last sign-in.
- `POST /api/v1/platform/tenants/{id}/suspend` and `/activate`. A suspended workspace cannot sign in; a token
  already issued keeps working until it expires (8 hours).

Nothing happens yet when a trial ends; plans and billing come in the next part.

## Part 8: selling to other firms, plans and billing

Workspaces now have a **plan** (price per month or per year, and how many active users and companies
it may have) and a **subscription** (complimentary, free trial, paid, or cancelled).

| Plan | Users | Companies | Monthly | Yearly |
|---|---|---|---|---|
| Starter | 5 | 1 | KES 7,500 | KES 75,000 |
| Business | 20 | 3 | KES 20,000 | KES 200,000 |
| Enterprise | no limit | no limit | KES 50,000 | KES 500,000 |

These are starting prices only; change them in the operator console. Workspaces set up by the operator
(including Pollux's own) are **complimentary**: Enterprise, never billed. A self-service sign-up starts a
trial on the `NEXUSPRISM_TRIAL_PLAN` plan (Business by default).

**For a customer** (permission `billing.manage`, given to group administrators): the **Billing** tab shows the
plan, trial or paid-until date, users and companies used against the limits, the plans to choose from
(monthly or yearly), and the invoices. Choosing a plan issues an invoice (`NP-2026-00001`), due in
`NEXUSPRISM_BILLING_DUE_DAYS` (7) days, for a period that starts when the trial or current paid period
ends. Choosing again replaces an unpaid invoice. The invoice shows `NEXUSPRISM_PAYMENT_INSTRUCTIONS`, for
example the M-Pesa paybill and bank account, and asks for the invoice number as the reference.

**For the operator**: open `/#/platform` and enter the platform admin key. The console has:

- **Workspaces**: plan, subscription, users, companies and last sign-in; change a subscription by hand
  (extend a trial, give a free month, cancel), suspend or reactivate.
- **Payments to confirm**: invoices waiting for payment. Confirming one (M-Pesa code or bank reference)
  moves the workspace to that plan, paid up to the end of the invoice's period.
- **All invoices** and **Plans** (add a plan, change prices and limits, stop offering one).

**What the subscription controls**

- Adding a user, or re-enabling one, beyond the plan's users is refused; so is adding a company beyond its
  companies.
- A banner warns in the last 7 days of a trial, in the last 5 days of a paid period, and while payment is
  overdue.
- When a trial ends, or `NEXUSPRISM_BILLING_GRACE_DAYS` (7) after a paid period ends, or when cancelled,
  the workspace is **read-only**: everyone can still sign in, see and export everything, and pay, but any
  change is refused (HTTP 402).

Not yet: online card or M-Pesa STK push payment (needs a merchant account with a provider such as
Safaricom Daraja, Flutterwave or Pesapal), proration when changing plan mid-period, and emailed invoices.

Operator API (with `X-Platform-Admin-Key`): `GET /api/v1/platform/plans`, `PUT /api/v1/platform/plans/{code}`,
`GET /api/v1/platform/invoices?status=ISSUED`, `POST /api/v1/platform/tenants/{id}/invoices/{invoiceId}/paid`
and `/void`, `PUT /api/v1/platform/tenants/{id}/subscription`.

## Part 9: selling to other firms, data import

A new firm brings its records in from spreadsheets under **Import** (`#/import`). Each kind has a template to
download; the person fills it in, saves it as CSV, checks it, and imports it.

| Import | Needs | Per company | Columns (* required) |
|---|---|---|---|
| Customers | `sales.manage` | no | code*, name*, tax_number, email, phone, address, currency, payment_terms_days |
| Suppliers | `purchasing.manage` | no | as customers, plus bank_details |
| Items | `inventory.manage` | no | code*, name*, description, kind (STOCK/SERVICE), unit, category, tax_code, sale_price, reorder_level |
| Chart of accounts | `accounting.manage` | yes | code*, name*, type*, is_bank |
| Opening stock | `inventory.adjust` | yes, with a date | item_code*, warehouse_code, quantity*, unit_cost* |
| Opening balances | `accounting.post` | yes, with a date | account_code*, account_name, debit, credit |

- **Checks**: every row goes through the same checks as a record typed in by hand, plus duplicates within the
  file. A check lists every problem by spreadsheet row and saves nothing.
- **All or nothing**: an import saves every row, or nothing if any row has a problem, so a file can be fixed
  and imported again without leaving half of it behind. Records that already exist are reported, not changed.
- **Files**: comma or semicolon separated, quoted values, Excel's byte-order mark, amounts such as `1,250,000.00`
  or `(300)`. Up to 5,000 rows at a time.
- **Opening stock** posts one stock adjustment per warehouse against retained earnings. Serial- and
  reel-tracked items are left to a stock adjustment that names each unit.
- **Opening balances** takes the trial balance at the opening date. It must balance. It posts one
  `OPENING_BALANCE` journal with whatever each account needs to reach its figure at that date, so opening stock
  imported first is not counted twice, accounts not in the file are set to zero, and importing the same
  trial balance again posts nothing.

Tax numbers on customers and suppliers now accept any country's format (4 to 30 letters, digits, `/` or `-`),
not only a KRA PIN, so Ugandan, Tanzanian and other firms can record their customers' TINs (migration V36).

Not yet: customers' and suppliers' open invoices (the receivables and payables stay as one figure each in the
opening balances), employees, and Excel `.xlsx` files directly.

API: `GET /api/v1/imports` lists the kinds; `POST /api/v1/imports/{kind}?entityId=&date=&apply=true|false` with
the CSV as the body (`text/csv`).

## Part 10: selling to other firms, white-label branding

Each workspace can put its own look on the ERP: **Overview → Branding** (administrators, `entities.manage`).

- **App name** (up to 40 characters), shown in the header, the browser tab and the sign-in page.
- **Main colour**, used for buttons, links, tabs and the field app's header. Colours too light for white text
  are refused (relative luminance above 0.45).
- **Logo** (PNG, JPEG or WebP), shown in the header, on the sign-in page and in the field app.
- **Hide "Powered by NexusPrism ERP"**, only on plans with white-label (Enterprise by default; the operator can
  tick it on any plan). If a workspace moves to a plan without it, the line comes back and the setting is kept.

**Sign-in page.** `/?workspace=<slug>` (and `/field.html?workspace=<slug>`) opens the workspace's branded sign-in
page; the organisation field is then filled in and hidden. The device remembers the workspace for next time, and
"Not your organisation?" forgets it. Without a link or a remembered workspace the page is NexusPrism's own.

**Own web address.** In the operator console (`#/platform`, Workspaces → Domain) the operator sets a domain such as
`erp.acme.co.ke`. Sign-in pages opened on that domain show the workspace's look. The domain must also be added to
the web service on Render, and the customer must point a CNAME record at the Render address.

**Field app.** The technician's app takes the colour, logo and name at sign-in and keeps them on the phone, so the
look holds without signal. Changes made in the office reach the phone the next time it opens with signal.

API: `GET /api/v1/branding`; `PUT /api/v1/branding` `{appName, primaryColor, hidePoweredBy}`;
`PUT|DELETE /api/v1/branding/logo`; public `GET /api/v1/branding/public?slug=|host=` and
`GET /api/v1/branding/public/logo?slug=`; operator `PUT /api/v1/platform/tenants/{id}/domain` `{domain}`.
Suspended workspaces have no public look (404).

## Part 11: on-premise edition and licence keys

For customers who run NexusPrism on their own servers. The same code runs in two modes:

- **SAAS** (default): Pollux's hosted service, billed per workspace (parts 8 and 9).
- **ON_PREMISE**: a customer's own servers, governed by a **signed licence key** instead of billing.
  The on-premise image is built with `EDITION=ON_PREMISE`; its entrypoint passes the mode as a Java
  system property, so an environment setting cannot switch it back to the hosted mode.

**Licence keys.** `NPLIC1.<payload>.<signature>`: the payload is JSON (customer, edition, users and
companies per workspace, workspaces, white-label, issue and end dates, grace days, support-until) and the
signature is Ed25519 by Pollux's private key. The app checks it offline with the public key built into
it (`licensing/licence-public-key.txt`), so a key cannot be altered or made up. See `tools/licence`.

**What the licence does.** On-premise, every workspace's "subscription" comes from the licence:
user and company limits, white-label, and state. Everyone sees a reminder 30 days before the end. Past
the end the grace days run (still working, with a warning); after them, and with no licence or a refused
one, the installation is **read-only** (the same 402 as an unpaid hosted workspace). No data is deleted.
The licence also caps the number of workspaces. Sign-up and monthly plans are switched off.

**Where the key comes from.** Installed in the operator console (stored in the database, takes effect at
once), or `NEXUSPRISM_LICENCE` / `NEXUSPRISM_LICENCE_FILE` until one is installed.

**Issuing.** On Pollux's hosted service, `NEXUSPRISM_LICENCE_SIGNING_KEY` turns on the operator
console's **Issue licences** tab with a register of every key issued. `tools/licence/LicenceTool.java`
issues keys offline.

**Install kit** (`deploy/on-premise`): Docker Compose with PostgreSQL 16, the app, and optional HTTPS
(Caddy, Let's Encrypt); `install.sh` (secrets, image from registry or file, start, health check),
`backup.sh`, `restore.sh`, `update.sh`, and an install guide for the customer's IT team.

**Releases.** The "Release (on-premise)" GitHub Action (run it with a version, or push a tag `v1.0.0`)
pushes `ghcr.io/polluxsolutionsltd-coder/nexusprism-erp-onprem:<version>` (private) and makes a GitHub
release with the image file (for servers without internet), the install kit and checksums. Customers
pull with a read-only token from Pollux, or load the file.

The operator console also gained **New workspace** (both modes): a workspace with its first company and
administrator, without the API.

API: `GET /api/v1/licence` (signed in); operator `GET|PUT /api/v1/platform/licence`,
`POST /api/v1/platform/licence/check`, `GET|POST /api/v1/platform/licences`.
