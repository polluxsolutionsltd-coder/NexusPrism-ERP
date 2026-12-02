# Architecture (Phase 0)

This describes what exists today. The full target design is in the product specification
(v3.0) and the review and build plan.

## Services

```
 React web portal ──► Java core (Spring Boot, :8080) ──► PostgreSQL 16
                           │  issues JWTs                    ▲
                           ▼                                 │
                 Node.js realtime (:8090) ── verifies JWTs ──┘ (later phases)
```

- **Java core** owns every transactional record: tenants, legal entities, users, roles,
  the audit log, and later finance, inventory, projects and payroll.
- **Node.js realtime** shares the JWT secret with the core and verifies its tokens. In
  later phases it takes device events, SLA timers and offline field-app sync.
- **Web** is a React single-page app that talks to the core through `/api`.

## Multi-tenancy

Every customer of the product is a **tenant**. A tenant holds one or more **legal entities**
(companies). Pollux Solutions and Millenium Instrumentation are two legal entities in the
first tenant, `pollux-group`.

Isolation is enforced by **PostgreSQL row-level security**, so it holds even if application
code forgets a filter:

1. The app connects as `erp_app`, which is not a superuser and has no `BYPASSRLS`.
   Migrations run as a separate owner role, `erp_owner`.
2. `TenantAwareDataSource` sets `app.current_tenant_id` on every connection it hands out,
   taken from the signed-in user's token, and clears it when the connection is returned.
3. Every tenant-scoped table has `FORCE ROW LEVEL SECURITY` and a policy
   `tenant_id = app_current_tenant()` for both reads and writes.
4. With no tenant set, every tenant-scoped table appears empty.

`TenantIsolationTest` checks each of these against a real database, including a check
that fails if a future table has a `tenant_id` column but no forced row-level security.

The `tenants` table itself uses non-forced row-level security so that login can resolve a
tenant slug through the owner-defined `resolve_tenant_id()` function. The app role still
only ever sees its own tenant row.

## Authentication and permissions

- `POST /api/v1/auth/login` takes an organisation slug, email and password and returns an
  HS256 JWT with `tenant_id`, `roles` and `perms` claims (8 hour lifetime by default).
- Endpoints check fine-grained permissions such as `users.manage` or `audit.read`.
- Built-in roles per tenant: `ADMIN` (all permissions) and `VIEWER` (read-only).
- Tenant provisioning (`POST /api/v1/platform/tenants`) is guarded by a platform admin key
  until a proper platform-operator login exists.

## Audit log

Sign-ins (successful and failed), tenant provisioning, user creation and company creation
are written to `audit_log`. The app role can insert and read but not update or delete.

## API (Phase 0)

| Method | Path | Permission |
|---|---|---|
| POST | `/api/v1/platform/tenants` | platform admin key |
| POST | `/api/v1/auth/login` | none |
| GET | `/api/v1/me` | signed in |
| GET / POST | `/api/v1/legal-entities` | `entities.read` / `entities.manage` |
| GET / POST | `/api/v1/users` | `users.read` / `users.manage` |
| GET | `/api/v1/roles` | `roles.read` |
| GET | `/api/v1/audit-log` | `audit.read` |
| GET | `/api/v1/realtime/whoami` (realtime) | signed in |

## Known gaps, planned next

- Refresh tokens, MFA, password reset and account lockout after repeated failures.
- Restricting users to specific legal entities.
- A platform-operator login to replace the admin key.
- Moving to asymmetric (RS256) tokens once more services verify them.
- Dockerfiles and deployment configuration.
