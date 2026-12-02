-- Phase 0: tenants, legal entities, users, roles and the audit log.
--
-- Tenant isolation is enforced by PostgreSQL row-level security, not by application code.
-- The running services connect as erp_app (no BYPASSRLS) and set
-- app.current_tenant_id on every connection they borrow from the pool. Every policy
-- compares tenant_id against that setting, so a query that forgets a WHERE clause
-- still only sees the current tenant's rows. With no tenant set, it sees nothing.

CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- Returns the tenant set for this connection, or NULL when none is set.
CREATE FUNCTION app_current_tenant() RETURNS uuid
    LANGUAGE sql STABLE
AS $$
    SELECT nullif(current_setting('app.current_tenant_id', true), '')::uuid
$$;

-- ---------------------------------------------------------------------------
-- Tenants: one per customer of the ERP. Pollux and Millenium share one tenant.
-- ---------------------------------------------------------------------------
CREATE TABLE tenants (
    id                      uuid PRIMARY KEY,
    slug                    text        NOT NULL UNIQUE CHECK (slug ~ '^[a-z0-9][a-z0-9-]{1,62}$'),
    name                    text        NOT NULL,
    base_currency           char(3)     NOT NULL,
    country_code            char(2)     NOT NULL,
    fiscal_year_start_month smallint    NOT NULL DEFAULT 1 CHECK (fiscal_year_start_month BETWEEN 1 AND 12),
    status                  text        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED')),
    created_at              timestamptz NOT NULL DEFAULT now()
);

-- ENABLE (not FORCE) so the owner-defined lookup function below can resolve a slug at
-- login time. The app role still only ever sees its own tenant row.
ALTER TABLE tenants ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_self ON tenants
    USING (id = app_current_tenant())
    WITH CHECK (id = app_current_tenant());

-- Resolves a tenant slug to its id before any tenant is set (used by login only).
CREATE FUNCTION resolve_tenant_id(p_slug text) RETURNS uuid
    LANGUAGE sql STABLE SECURITY DEFINER
    SET search_path = public, pg_temp
AS $$
    SELECT id FROM tenants WHERE slug = p_slug AND status = 'ACTIVE'
$$;
REVOKE ALL ON FUNCTION resolve_tenant_id(text) FROM PUBLIC;

-- ---------------------------------------------------------------------------
-- Legal entities: the companies inside a tenant (e.g. Pollux, Millenium).
-- ---------------------------------------------------------------------------
CREATE TABLE legal_entities (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id     uuid        NOT NULL REFERENCES tenants (id),
    code          text        NOT NULL CHECK (code ~ '^[A-Z0-9_-]{2,20}$'),
    name          text        NOT NULL,
    tax_pin       text,
    base_currency char(3)     NOT NULL,
    country_code  char(2)     NOT NULL,
    is_active     boolean     NOT NULL DEFAULT true,
    created_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id)
);

-- ---------------------------------------------------------------------------
-- Users, roles and role assignments.
-- ---------------------------------------------------------------------------
CREATE TABLE users (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id     uuid        NOT NULL REFERENCES tenants (id),
    email         text        NOT NULL CHECK (email = lower(email)),
    full_name     text        NOT NULL,
    password_hash text        NOT NULL,
    status        text        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    mfa_enabled   boolean     NOT NULL DEFAULT false,
    last_login_at timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, email),
    UNIQUE (tenant_id, id)
);

CREATE TABLE roles (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id   uuid        NOT NULL REFERENCES tenants (id),
    code        text        NOT NULL CHECK (code ~ '^[A-Z0-9_]{2,40}$'),
    name        text        NOT NULL,
    permissions text[]      NOT NULL DEFAULT '{}',
    is_system   boolean     NOT NULL DEFAULT false,
    created_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id)
);

-- Composite foreign keys make it impossible to assign a role from another tenant.
CREATE TABLE user_roles (
    tenant_id uuid NOT NULL,
    user_id   uuid NOT NULL,
    role_id   uuid NOT NULL,
    PRIMARY KEY (user_id, role_id),
    FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, role_id) REFERENCES roles (tenant_id, id) ON DELETE CASCADE
);

-- ---------------------------------------------------------------------------
-- Audit log: append-only record of who did what.
-- ---------------------------------------------------------------------------
CREATE TABLE audit_log (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id     uuid        NOT NULL REFERENCES tenants (id),
    occurred_at   timestamptz NOT NULL DEFAULT now(),
    actor_user_id uuid,
    action        text        NOT NULL,
    entity_type   text        NOT NULL,
    entity_id     text,
    details       jsonb       NOT NULL DEFAULT '{}'
);
CREATE INDEX audit_log_tenant_time_idx ON audit_log (tenant_id, occurred_at DESC);

-- ---------------------------------------------------------------------------
-- Row-level security on every tenant-scoped table, forced even for the owner.
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['legal_entities', 'users', 'roles', 'user_roles', 'audit_log'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

-- ---------------------------------------------------------------------------
-- Grants for the application role.
-- ---------------------------------------------------------------------------
GRANT EXECUTE ON FUNCTION app_current_tenant() TO erp_app;
GRANT EXECUTE ON FUNCTION resolve_tenant_id(text) TO erp_app;
GRANT SELECT, INSERT, UPDATE ON tenants, legal_entities, users, roles TO erp_app;
GRANT SELECT, INSERT, DELETE ON user_roles TO erp_app;
-- No UPDATE or DELETE on the audit log: it is append-only for the app.
GRANT SELECT, INSERT ON audit_log TO erp_app;
