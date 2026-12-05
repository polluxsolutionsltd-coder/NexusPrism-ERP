# NexusPrism ERP: Version History

The release history of NexusPrism ERP, from the first commit to the current build, by phase and by pull request.
Every change reached `main` through a reviewed pull request (PR) in
`polluxsolutionsltd-coder/nexusprism-erp`; the PR number links each feature to its code.

## Current version

| | |
|---|---|
| Build | 5 December 2026, `main` at commit `7284e63` (after PR 42) |
| Source backup | `code-backup/2026-12-05/` in the project files; GitHub tag `backup-2026-12-05` to be created by the owner (see [code-access-and-backup.md](code-access-and-backup.md)) |
| Database schema | Flyway migration **V38** (`V38__on_premise_licences.sql`) |
| Core library version | `0.1.0-SNAPSHOT` (`services/core/build.gradle.kts`) |
| On-premise version numbers | None issued yet. The first on-premise release will be **1.0.0**, built by the *Release (on-premise)* workflow once Pollux's licence public key is set up |

### Version numbering from now on

- On-premise releases use **semantic versions** `MAJOR.MINOR.PATCH` (for example `1.0.0`, `1.1.0`, `1.1.1`) and are
  tagged `v<version>`, which triggers the release workflow.
  - **MAJOR**: a change that needs customer action beyond `update.sh` (for example a new licence format).
  - **MINOR**: new features or modules; database migrations are allowed.
  - **PATCH**: fixes only.
- The hosted (SaaS) service follows `main` continuously; each deploy is identified by its commit.
- Add an entry to the top of the release table below for every merged PR, and a section for every tagged release.

---

## Release summary

| Release | Dates | PRs | Migrations | Highlights |
|---|---|---|---|---|
| Phase 0: foundations | 2 Dec 2026 | 1–5 | V1 | Multi-tenant core, sign-in, roles, audit log, Render preview |
| Phase 1: sell, buy, account | 2–3 Dec 2026 | 6–15 | V2–V11 | Accounting, sales, purchasing, KRA eTIMS, intercompany, PDFs, business lines, commissions, tenders and projects |
| Phase 2: stock and projects | 3 Dec 2026 | 16–20 | V12–V16 | Inventory, BOQs, requisitions, timesheets, job costing, project billing, data centre builds, certificates, handover, attachments |
| Phase 3: people | 3–4 Dec 2026 | 21–23 | V17–V18 | Employees, leave, certifications, Kenya payroll, KYC attachments |
| Phase 4: after-sales | 4 Dec 2026 | 24–31 | V19–V29 | Installed base, service contracts, helpdesk, maintenance, RMA, users, department roles, field app, engineering |
| Phase 5: advanced finance and SaaS | 4 Dec 2026 | 32–42 | V30–V38 | Device health, IFRS 15, consolidation, country packs, sign-up, billing, import, field app redesign, white-label, on-premise |
| Documentation and backup | 5 Dec 2026 | 43 | – | User, administrator and installation manuals, version history, code documentation, source backup |

---

## Detailed history by pull request

Dates are merge dates (UTC).

### Phase 0: multi-tenant foundations

| PR | Merged | Change |
|---|---|---|
| 1 | 2026-12-02 | **Phase 0: multi-tenant foundations.** Java 21 / Spring Boot core, PostgreSQL row-level security per tenant, legal entities, users, ADMIN and VIEWER roles, JWT sign-in, audit log, Node.js realtime gateway, React portal, CI. Migration V1 |
| 2 | 2026-12-02 | Brand the portal (NexusPrism logo) and add the free hosted preview on Render (`render.yaml`, `Dockerfile`, entrypoint) |
| 3 | 2026-12-02 | Accept Neon-style `DATABASE_URL` in the deploy entrypoint |
| 4 | 2026-12-02 | Tune the JVM for Render's free 512 MB instance |
| 5 | 2026-12-02 | Accept JDBC-style `DATABASE_URL` and log what was received (password masked) |

### Phase 1: sell, buy, account

| PR | Merged | Change |
|---|---|---|
| 6 | 2026-12-02 | **Phase 1a: accounting core.** Chart of accounts (47 default Kenyan accounts), business lines, journals, lock date, trial balance, P&L, account ledger; database-enforced balancing and immutability. V2 |
| 7 | 2026-12-02 | **Phase 1b: sales and receivables.** Customers, quotations, invoices, credit notes, receipts with withholding, foreign currency, AR ageing. V3 |
| 8 | 2026-12-02 | **Phase 1c: purchasing and payables.** Suppliers, purchase orders with approval, bills, payments, AP ageing. V4 |
| 9 | 2026-12-02 | **Phase 1d: KRA eTIMS.** Off / simulator / live OSCU per company, queued submissions, signed receipts and QR. V5 |
| 10 | 2026-12-02 | **Phase 1e: Pollux–Millenium intercompany.** Group-company links, matching bills, linked credit notes, reconciliation. V6 |
| 11 | 2026-12-03 | Ask users to sign in again when their permissions change |
| 12 | 2026-12-03 | Company profiles and logos on all documents; server-side PDFs with view, download and print. V7 |
| 13 | 2026-12-03 | Business lines on every document; commission agents, agreements, payouts and private statements. V8, V9 (hardware supply line) |
| 14 | 2026-12-03 | Tenders from bid to result (win/loss analysis), and projects from idea, customer or award to support. V10 |
| 15 | 2026-12-03 | Thousands separators on amounts, editable quoted amount on projects, agent improvements. V11 |

### Phase 2: stock and projects

| PR | Merged | Change |
|---|---|---|
| 16 | 2026-12-03 | **Inventory.** Serial and reel tracking, warehouses and vans, goods received, issues, returns, transfers, adjustments, moving average cost. V12 |
| 17 | 2026-12-03 | **Project delivery.** Bills of quantities, material requisitions with approval, staff rates, timesheets, job costing. V13 |
| 18 | 2026-12-03 | **Project billing.** Milestones, retainers, time and materials; sprints for software projects. V14 |
| 19 | 2026-12-03 | **Data centre builds.** Zones and rack elevations, port schedules, test/calibration certificates, digital handover with on-screen signature. V15 |
| 20 | 2026-12-03 | Attach files to projects by stage, tenders, customers and suppliers. V16 |

### Phase 3: people

| PR | Merged | Change |
|---|---|---|
| 21 | 2026-12-03 | **Employees, leave and certifications.** Kenya Employment Act leave types, public holidays, balances, approvals, expiry tracking. V17 |
| 22 | 2026-12-03 | **Kenya payroll.** Pay terms, monthly runs, PAYE/NSSF/SHIF/housing levy/NITA, payslips, ledger posting, return files. V18 |
| 23 | 2026-12-04 | Attach KYC and award documents while adding customers, projects and tenders |

### Phase 4: after-sales, roles and engineering

| PR | Merged | Change |
|---|---|---|
| 24 | 2026-12-04 | **Installed base and service contracts** with recurring billing and renewals. V19 |
| 25 | 2026-12-04 | **Helpdesk** with SLA response and resolution targets on business-hours or 24/7 clocks. V20 |
| 26 | 2026-12-04 | **Maintenance and calibration** planning and visits; **returns (RMA)**. V21 |
| 27 | 2026-12-04 | **User management** (add, roles, disable, reset password) and clearer employee sign-in linking |
| 28 | 2026-12-04 | **Department roles**, editable permissions matrix, HR approval of employee changes. V22, V23 |
| 29 | 2026-12-04 | **Offline field app** for technicians (installable web app, offline queue, photos). V24, V25 |
| 30 | 2026-12-04 | **Engineering**: products, BOMs by revision, change orders, firmware releases. V26, V27 |
| 31 | 2026-12-04 | Department heads and subordinate roles; personal Overview ("My profile", "Where I can work"). V28, V29 |

### Phase 5: advanced finance and selling the ERP

| PR | Merged | Change |
|---|---|---|
| 32 | 2026-12-04 | **Device health** events from product platforms, integration keys, monitoring tickets, metered usage billing. V30 |
| 33 | 2026-12-04 | **IFRS 15** revenue deferral, revenue arrangements, recognition run. V31 |
| 34 | 2026-12-04 | **Group consolidation** with currency translation (IAS 21) and intercompany eliminations. V32 |
| 35 | 2026-12-04 | **Country packs, sales tax**: Uganda, Tanzania, Rwanda, Ethiopia, Djibouti, Somaliland (plus Kenya) |
| 36 | 2026-12-04 | **Country packs, payroll**: Uganda, Tanzania, Rwanda, Ethiopia. V33 |
| 37 | 2026-12-04 | **Self-service sign-up** with free trial and getting-started checklist. V34 |
| 38 | 2026-12-04 | **Plans and billing** for customer workspaces; operator console; read-only on lapse. V35 |
| 39 | 2026-12-04 | **Data import** from CSV: customers, suppliers, items, chart, opening stock and balances. V36 |
| 40 | 2026-12-04 | **Field app redesign**: card-based UI with bottom navigation |
| 41 | 2026-12-04 | **White-label branding**: name, colour, logo, branded sign-in, own domain. V37 |
| 42 | 2026-12-04 | **On-premise edition**: signed licence keys, install kit, backup/restore/update scripts, release workflow. V38 |

### Documentation

| PR | Merged | Change |
|---|---|---|
| 43 | open | User manual, administrator manual, installation manual, this version history, code documentation and backup instructions (`docs/manuals/`) |

---

## Known limitations in the current version

Carried from the phase documents (`docs/phase-1.md` to `docs/phase-5.md`):

- **Security**: no self-service password reset, MFA, refresh tokens or lockout after failed sign-ins yet; no email
  verification on sign-up.
- **eTIMS**: tested against a local stub only; device initialisation and item registration happen outside the ERP.
- **Purchasing**: no supplier credit notes or three-way matching.
- **Revenue**: no contract modifications, variable consideration or foreign-currency arrangements.
- **Consolidation**: whole group only; no unrealised-profit or investment eliminations; no minority interests.
- **Country packs**: no Djibouti or Somaliland payroll; no connection to EFRIS, VFD/EFD or EBM; some rate changes
  noted in `docs/phase-5.md` are not yet modelled.
- **Billing**: no online card or M-Pesa STK payments, proration or emailed invoices.
- **Import**: no open invoices, employees or `.xlsx` files.
- **On-premise**: licence public key not yet set up, so no on-premise release can be built yet.
- **Statutory rates**: must be checked by a local adviser before the first live payroll in each country.
