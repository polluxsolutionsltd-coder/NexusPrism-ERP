# NexusPrism ERP: Code Documentation

A guide to the source code for developers who maintain or extend NexusPrism ERP. It complements the design notes
in `docs/architecture.md`, `docs/adr/0001-stack-and-tenancy.md` and the per-phase documents `docs/phase-1.md` to
`docs/phase-5.md`, which describe each module's rules and API in detail.

State described: `main` at commit `7284e63` (5 December 2026, after PR 42).

---

## 1. Overview

| Part | Path | Language / framework | Size (approx.) |
|---|---|---|---|
| Core API | `services/core` | Java 21, Spring Boot 4.2, `JdbcClient` (plain SQL), Flyway, OpenPDF | 139 classes, 28,800 lines |
| Database schema | `services/core/src/main/resources/db/migration` | PostgreSQL 16 SQL (+ 4 Java migrations) | 38 migrations, 4,800 lines |
| Core tests | `services/core/src/test` | JUnit 5 against a real PostgreSQL | 39 test classes, 5,700 lines |
| Web portal and field app | `web` | React 19, TypeScript, Vite | 19,000 lines |
| Realtime gateway | `services/realtime` | Node.js 22, TypeScript, Fastify | Skeleton (JWT verification) |
| Deployment | `Dockerfile`, `render.yaml`, `infra/`, `deploy/on-premise/` | Docker, Bash, Caddy | – |
| Licence tool | `tools/licence/LicenceTool.java` | Java 21 single-file program | – |
| CI / release | `.github/workflows/ci.yml`, `release.yml` | GitHub Actions | – |

```
 Browser (React portal, /)            Phone (field app, /field.html, offline PWA)
          │                                     │
          └───────────── HTTPS /api/v1 ─────────┘
                              │
               Java core (Spring Boot, :8080)  ◄── product platforms (X-Api-Key, /api/v1/ingest/events)
               serves the built web app too
                              │  connects as erp_app (row-level security)
                              ▼
                        PostgreSQL 16
```

## 2. Repository layout

```
.
├── Dockerfile                  one image: builds web, then the core jar with web/dist inside
├── render.yaml                 Render Blueprint (free web service + Postgres)
├── docker-compose.yml          local dev: Postgres 16 + Redis
├── infra/
│   ├── db/init.sql             creates erp_owner / erp_app roles and the database (dev, CI)
│   └── deploy/entrypoint.sh    container start: parses DATABASE_URL, creates erp_app, starts Java
├── deploy/on-premise/          customer install kit (compose, install/backup/restore/update scripts, Caddy)
├── scripts/seed-dev.sh         creates the pollux-group workspace locally
├── tools/licence/              offline licence key tool and key-pair instructions
├── docs/                       architecture, ADRs, phase documents, manuals (docs/manuals)
├── services/
│   ├── core/                   Java core API
│   └── realtime/               Node.js gateway (skeleton)
└── web/                        React portal and field app
```

## 3. Core API (`services/core`)

### 3.1 Package map

All code is under `ke.nexusprism.erp`. Each package is a module with its controller(s), service(s) and
repository code.

| Package | Responsibility | REST controllers |
|---|---|---|
| `tenancy` | `TenantAwareDataSource` sets `app.current_tenant_id` on every connection; `TenantContext` | – |
| `security` | JWT (`TokenService`), `SecurityConfig`, permission constants (`Permissions`) and catalogue, tenant filter, platform admin key filter, integration key filter | – |
| `auth` | Sign-in | `AuthController` |
| `identity` | Users, roles, built-in department roles (`BuiltInRoles`) | `UserController`, `RoleController` |
| `entities` | Legal entities (companies), profiles, logos | `LegalEntityController` |
| `audit` | Append-only audit log | `AuditController` |
| `platform` | Operator API: tenants, provisioning, suspend, domains | `PlatformController` |
| `signup` | Self-service sign-up and onboarding checklist | `SignupController`, `OnboardingController` |
| `billing` | Plans, subscriptions, platform invoices, read-only enforcement | `BillingController`, `PlatformBillingController` |
| `licensing` | On-premise licence codec (Ed25519), licence state, issuing register | `LicenceController` |
| `branding` | White-label name, colour, logo, public branding | `BrandingController` |
| `countries` | Country packs (`CountryPacks.java`): tax rates, labels, payroll availability | `CountryPackController` |
| `accounting` | Chart, business lines, `LedgerService` (only writer to the ledger), journals, reports | `ChartController`, `JournalController`, `ReportController` |
| `revenue` | IFRS 15 schedules, arrangements, recognition run | `RevenueController` |
| `consolidation` | Group consolidation, translation rates, eliminations | `ConsolidationController` |
| `sales` | Customers, quotations, invoices, credit notes, receipts, AR ageing | `CustomerController`, `QuotationController`, `SalesInvoiceController` |
| `purchasing` | Suppliers, purchase orders, bills, payments, AP ageing | `SupplierController`, `PurchaseOrderController`, `PurchasingController` |
| `etims` | KRA eTIMS settings, submission queue, OSCU client and simulator | `EtimsController` |
| `intercompany` | Group links, matching bills, reconciliation | `IntercompanyController` |
| `commissions` | Agents, agreements, accruals, payouts, statements | `CommissionController` |
| `projects` | Tenders, projects, BOQ, requisitions, staff, timesheets, costing, billing, sprints, builds, certificates, handovers | 12 controllers |
| `inventory` | Items, warehouses, stock moves, GRNs, serials, reels | `MasterDataController`, `InventoryController` |
| `hr` | Employees, leave, certifications, change requests | `EmployeeController`, `LeaveController`, `EmployeeChangeController` |
| `payroll` | Pay terms, runs, `PayCalculator`, country rates | `PayController`, `PayrollRunController`, `CountryPayrollRatesController` |
| `service` | Assets, contracts, tickets (`SlaClock`), maintenance, returns, devices, usage, field sync | 8 controllers incl. `FieldController` |
| `engineering` | Products, BOMs, change orders, firmware | `ProductController`, `ChangeController`, `FirmwareController` |
| `integrations` | Integration keys for device platforms | `IntegrationKeyController` |
| `imports` | CSV import of master data and opening balances | `ImportController` |
| `attachments` | File attachments stored in the database | `AttachmentController` |
| `documents` | Server-side PDFs (`documents/pdf`) | `DocumentPdfController` |
| `demo` | Demo workspace seeding on start-up | – |
| `web` | `ApiException`, `ApiExceptionHandler` (problem details), lenient amount parsing | – |

### 3.2 Request lifecycle

1. `SecurityConfig` checks the `Authorization: Bearer <JWT>` header (or `X-Platform-Admin-Key` for `/api/v1/platform/**`,
   or `X-Api-Key` for `/api/v1/ingest/**`).
2. `TenantContextFilter` puts the token's `tenant_id` into `TenantContext`.
3. The controller checks a fine-grained permission (for example `sales.post`) from the token's `perms` claim.
4. Services use `JdbcClient`. Every connection from `TenantAwareDataSource` has `app.current_tenant_id` set, so
   PostgreSQL row-level security only shows and accepts that tenant's rows.
5. Errors are thrown as `ApiException` and returned as RFC 7807 problem details by `ApiExceptionHandler`.
6. `billing/SubscriptionGuardFilter` checks the subscription or licence on writes; a read-only workspace gets HTTP 402.

### 3.3 Rules enforced by the database

- **Tenant isolation**: every tenant-scoped table has `FORCE ROW LEVEL SECURITY` and a policy on
  `tenant_id = app_current_tenant()`. `TenantIsolationTest` fails the build if a new table has `tenant_id` but no
  forced RLS.
- **Ledger integrity**: deferred trigger `journal_entry_balanced` (entries balance, ≥ 2 lines), `journal_entry_lock`
  (no posting into locked periods), composite foreign keys (account belongs to the entry's company), `erp_app` has
  only `SELECT, INSERT` on journal tables, unique `reversal_of`.
- **Immutability**: posted invoices, bills and their lines, signed eTIMS submissions, signed handovers and the
  audit log cannot be updated or deleted by the app role.

### 3.4 Database migrations

Flyway runs on start as the owner role. Never edit a migration that has been released; add a new one.

| Range | Content |
|---|---|
| V1 | Tenants, legal entities, users, roles, audit log, RLS helpers |
| V2–V11 | Accounting, sales, purchasing, eTIMS, intercompany, company profiles, business lines and commissions, tenders and projects |
| V12–V16 | Inventory, project delivery, project billing, builds/certificates/handover, attachments |
| V17–V18 | People, payroll |
| V19–V29 | Installed base and contracts, helpdesk, maintenance and returns, roles and change requests, field app, engineering, role hierarchy (V23, V25, V27, V29 are Java migrations in `src/main/java/db/migration`) |
| V30–V38 | Device events, revenue recognition, consolidation, payroll country packs, sign-up, plans and billing, tax numbers, white-label, on-premise licences |

### 3.5 Adding a feature: checklist

1. New migration `V<next>__<name>.sql`: tables with `tenant_id`, `ENABLE` + `FORCE ROW LEVEL SECURITY`, policy,
   grants to `erp_app` (only what is needed).
2. New permissions in `Permissions.java` and `PermissionCatalog`; add them to the relevant built-in roles in
   `BuiltInRoles.java`, plus a Java migration to give existing tenants the change.
3. Service + controller in the module package; check permissions in the controller.
4. Integration test extending the existing test support (`ApiTestSupport`) against PostgreSQL.
5. Web screen under `web/src/pages/<module>`; gate it with `can('<permission>')`.
6. Update the phase document and the manuals in `docs/manuals/`, and add the PR to `version-history.md`.

## 4. Web portal and field app (`web`)

| Path | What it is |
|---|---|
| `src/main.tsx`, `src/App.tsx` | Portal entry; sign-in, sign-up, operator console route (`#/platform`), shell with sections (`SECTIONS`) gated by permission |
| `src/api.ts`, `src/session.tsx`, `src/hooks.ts` | API client with the token, session context (`can()`, current company), `useLoad`/`useRoute` hooks |
| `src/permissions.ts` | Module catalogue and access levels used by the roles screens |
| `src/branding.tsx` | White-label theme, logo, remembered workspace |
| `src/components/` | Shared UI: line editor, attachments, PDF document actions, ageing report, pickers |
| `src/pages/<module>/` | One folder per section (sales, purchasing, projects, service, inventory, people, accounting, commissions, engineering, intercompany, etims) plus Overview, Users, Roles, Branding, Billing, Import, Platform, Signup |
| `src/field/` | Field app: `FieldApp.tsx` UI, `store.ts` (IndexedDB on the phone), `sync.ts` (offline queue with client ids), entry `field.html` |
| `public/field-sw.js`, `field.webmanifest` | Service worker and manifest so the field app installs and works offline |

Routing is hash-based (`#/sales/invoices`). The production build (`npm run build`) goes into `web/dist`, which the
Dockerfile copies into the Java jar so the core serves the app.

## 5. Realtime gateway (`services/realtime`)

A Fastify skeleton that verifies the core's JWTs (`/api/v1/realtime/whoami`). Reserved for MQTT device events, SLA
timers and sync at scale. It is not deployed by `render.yaml` or the on-premise kit today; device events go to the
core's `/api/v1/ingest/events`.

## 6. Build, test and CI

| Command | Where | What |
|---|---|---|
| `./gradlew build` | `services/core` | Compile and run all tests (needs PostgreSQL with `infra/db/init.sql`) |
| `./gradlew bootRun` | `services/core` | Run the API on :8080 |
| `npm run build` | `web` | Type-check and build the portal |
| `npm test`, `npm run typecheck` | `services/realtime` | Gateway tests |
| `docker build .` | root | Production image (SaaS); `--build-arg EDITION=ON_PREMISE` for on-premise |

**CI** (`.github/workflows/ci.yml`) runs on every pull request and push to `main`: core build and tests against a
PostgreSQL 16 service, deploy-script syntax and entrypoint tests, on-premise compose validation, realtime tests, web
build.

**Release** (`.github/workflows/release.yml`) runs on a `v*` tag or manually: builds and pushes the on-premise image
to GHCR, and creates a GitHub release with the image file, install kit and checksums.

## 7. API reference

All endpoints are under `/api/v1` and return JSON (PDF endpoints return `application/pdf`). The detailed tables of
method, path and permission are in the phase documents:

| Area | Document |
|---|---|
| Auth, users, roles, legal entities, audit, platform | `docs/architecture.md` |
| Accounting, sales, purchasing, eTIMS, intercompany, PDFs, commissions, tenders and projects | `docs/phase-1.md` |
| Inventory, project delivery, billing, builds | `docs/phase-2.md` |
| HR and payroll | `docs/phase-3.md` |
| Service, helpdesk, maintenance, returns, field app | `docs/phase-4.md` |
| Engineering, devices, IFRS 15, consolidation, country packs, sign-up, billing, import, branding, licences | `docs/phase-5.md` |

Base paths by controller: `/auth`, `/legal-entities`, `/users`, `/roles`, `/audit-log`, `/platform`, `/signup`,
`/onboarding`, `/billing`, `/licence`, `/branding`, `/country-packs`, `/accounting` (`/journals`, `/reports`,
`/consolidation`), `/revenue`, `/sales` (`/customers`, `/quotations`, invoices, receipts), `/purchasing` (`/suppliers`,
`/orders`, bills, payments), `/etims`, `/intercompany`, `/commissions`, `/tenders`, `/projects` (and
`/projects/{id}/boq|build|certificates|handovers|billing|costing|sprints`, `/projects/requisitions|staff|timesheets`),
`/inventory`, `/hr`, `/payroll`, `/payroll/country-rates`, `/service/assets|contracts|tickets|maintenance|returns|usage|devices`,
`/field`, `/engineering/products|changes|firmware`, `/integrations/keys`, `/ingest/events`, `/imports`, `/attachments`,
`/documents`.

## 8. Configuration

All settings are in `services/core/src/main/resources/application.yml` and read from environment variables; see the
Installation Manual, section A3. Development defaults (`dev-only-…`) must be overridden anywhere shared.

## 9. Coding conventions

- Plain SQL through `JdbcClient`, no ORM, so RLS behaviour stays visible.
- Money as `BigDecimal`, rounded per line; amounts in base currency are worked out as differences of rounded running
  totals so part-payments clear exactly.
- Documents: draft → posted (frozen) → corrected by a new document, never edited.
- Permissions are checked server-side; the web only hides what the server would refuse.
- Every change goes through a pull request with CI green.
