# NexusPrism ERP

ERP for engineering and software development firms: structured cabling and data centre
projects, IoT hardware, bespoke software delivery, and post-installation support. It is
built as a multi-tenant SaaS product. Pollux Solutions and Millenium Instrumentation are
the first tenant, with one legal entity each.

> **Status:** Phases 0 to 3 are delivered: tenants and companies, sales, purchasing, accounting,
> KRA eTIMS, intercompany, business lines and commissions, tenders and projects, inventory,
> project delivery and billing, cabling and data centre builds, HR and payroll. Phase 4
> (after-sales, including the offline field app for technicians) is delivered. Phase 5 is under
> way: engineering (BOMs, change orders, firmware), device health and usage billing from the
> product platforms, IFRS 15 revenue recognition, group consolidation, sales tax packs for six more countries and payroll for Uganda, Tanzania, Rwanda and Ethiopia are in, and firms can sign up for a free trial pay for a plan and import their data from spreadsheets themselves. See [docs/architecture.md](docs/architecture.md),
> [docs/phase-1.md](docs/phase-1.md), [docs/phase-2.md](docs/phase-2.md),
> [docs/phase-3.md](docs/phase-3.md), [docs/phase-4.md](docs/phase-4.md) and [docs/phase-5.md](docs/phase-5.md).

## Manuals

User, administrator and installation manuals, the version history, code documentation and backup
instructions are in [docs/manuals](docs/manuals/README.md).

## Repository layout

| Path | What it is |
|---|---|
| `services/core` | Java 21 / Spring Boot transactional core: auth, tenancy, and later finance, inventory, projects, payroll |
| `services/realtime` | Node.js / TypeScript gateway: later MQTT device events, SLA timers and offline sync |
| `web` | React / TypeScript web portal |
| `infra/db/init.sql` | Creates the two database roles (`erp_owner`, `erp_app`) and the database |
| `docs/` | Architecture notes and decision records |
| `scripts/seed-dev.sh` | Creates a local Pollux Group tenant with Pollux and Millenium |

## Running locally

Prerequisites: Java 21, Node.js 22, and Docker (or a local PostgreSQL 16).

```bash
# 1. Database and Redis
docker compose up -d

# 2. Core API on :8080 (runs migrations on start)
cd services/core && ./gradlew bootRun

# 3. Realtime gateway on :8090
cd services/realtime && npm install && npm run dev

# 4. Web portal on :5173
cd web && npm install && npm run dev

# 5. Create the Pollux Group tenant
./scripts/seed-dev.sh
```

Then sign in at http://localhost:5173 with organisation `pollux-group`,
`admin@pollux.test` and `change-me-dev-password`.

## Tests

```bash
cd services/core && ./gradlew test      # needs PostgreSQL with infra/db/init.sql applied
cd services/realtime && npm test
cd web && npm run build
```

The core tests run against a real PostgreSQL, because tenant isolation is enforced by
the database and must be tested there.

## Hosted preview (Render, free tier)

`render.yaml` deploys the whole app as one free Render web service plus a free Render
Postgres database. The root `Dockerfile` builds the web portal into the Java service, and
`infra/deploy/entrypoint.sh` creates the restricted `erp_app` role before starting.

1. Sign in at https://dashboard.render.com with GitHub and allow access to this repository.
2. Choose **New > Blueprint**, pick this repository, and click **Apply**.
3. When asked, enter `DEMO_ADMIN_PASSWORD` and `DEMO_VIEWER_PASSWORD` (12+ characters each).

On first start the app creates the demo organisation `pollux-group` with Pollux and
Millenium, an admin (`admin@pollux.demo`) and two read-only users
(`finance@pollux.demo`, `engineer@millenium.demo`).

Free-tier limits: the service sleeps after about 15 minutes idle (the next visit takes
about a minute to wake), and the free database expires 30 days after creation.

## Configuration

All settings have development defaults that **must** be overridden in any shared environment.

| Variable | Used by | Purpose |
|---|---|---|
| `DB_URL` | core | JDBC URL, default `jdbc:postgresql://localhost:5432/nexusprism` |
| `DB_APP_USER` / `DB_APP_PASSWORD` | core | Restricted runtime role (`erp_app`) |
| `DB_OWNER_USER` / `DB_OWNER_PASSWORD` | core | Schema owner used only for migrations (`erp_owner`) |
| `JWT_SECRET` | core, realtime | Shared HS256 secret, at least 32 bytes |
| `JWT_ISSUER` | core, realtime | Token issuer, default `nexusprism-core` |
| `PLATFORM_ADMIN_KEY` | core | Key for `POST /api/v1/platform/tenants` |
| `NEXUSPRISM_LICENCE_SIGNING_KEY` | core | Pollux's hosted service only: private key for issuing on-premise licences (see `tools/licence`) |
| `NEXUSPRISM_LICENCE` / `NEXUSPRISM_LICENCE_FILE` | core | On-premise: a licence key, until one is installed in the operator console |
| `NEXUSPRISM_SIGNUP_ENABLED` | core | `true` opens self-service sign-up (see docs/phase-5.md, part 7) |
| `NEXUSPRISM_PAYMENT_INSTRUCTIONS` | core | How customers pay their subscription (M-Pesa paybill, bank account), shown on every invoice |
| `NEXUSPRISM_DEMO_ENABLED` | core | Create the `pollux-group` demo organisation on start-up |
| `DEMO_ADMIN_PASSWORD` / `DEMO_VIEWER_PASSWORD` | core | Passwords for the demo users |
| `DATABASE_URL` / `APP_DB_PASSWORD` | container | Hosted deployments: owner connection string, and the password to give `erp_app` |

## On-premise edition

Customers can run NexusPrism on their own servers under a signed licence key: see
[deploy/on-premise/README.md](deploy/on-premise/README.md) (install guide), [tools/licence](tools/licence/README.md)
(issuing keys) and docs/phase-5.md part 11.
