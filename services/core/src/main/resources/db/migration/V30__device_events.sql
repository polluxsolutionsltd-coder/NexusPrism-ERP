-- Phase 5, part 2: device health and usage from the product platforms (JETTEX, KOIP, ECTS
-- and others). The platforms already collect device data; the ERP only takes what it needs:
-- health and fault events, which open helpdesk tickets, and usage counts, which bill
-- metered service contracts.
--
-- A platform sends events with an integration key made in the ERP. The key belongs to one
-- company; only a hash of it is stored.

CREATE TABLE integration_keys (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    name            text        NOT NULL CHECK (length(trim(name)) > 0),
    -- The first part of the key, shown in lists and used to find it; unique across tenants.
    prefix          text        NOT NULL UNIQUE CHECK (prefix ~ '^[a-z0-9]{10}$'),
    key_hash        text        NOT NULL CHECK (key_hash ~ '^[0-9a-f]{64}$'),
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    last_used_at    timestamptz,
    revoked_at      timestamptz,
    revoked_by      uuid,
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    UNIQUE (tenant_id, legal_entity_id, id)
);

-- Finds a key by its prefix before the tenant is known (the request carries no other clue).
-- Row security lets a key be read by its prefix only while this function names it; that row
-- holds only a hash, which is no use without the secret.
CREATE FUNCTION resolve_integration_key(p_prefix text)
    RETURNS TABLE (tenant_id uuid, key_id uuid, legal_entity_id uuid, key_hash text, revoked boolean)
    LANGUAGE plpgsql SECURITY DEFINER
    SET search_path = public, pg_temp
AS $$
BEGIN
    PERFORM set_config('app.integration_key_prefix', p_prefix, true);
    RETURN QUERY
        SELECT k.tenant_id, k.id, k.legal_entity_id, k.key_hash, k.revoked_at IS NOT NULL
        FROM integration_keys k JOIN tenants t ON t.id = k.tenant_id
        WHERE k.prefix = p_prefix AND t.status = 'ACTIVE';
    PERFORM set_config('app.integration_key_prefix', '', true);
END
$$;
REVOKE ALL ON FUNCTION resolve_integration_key(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION resolve_integration_key(text) TO erp_app;

-- The device id the product platform knows the unit by, and what it last reported.
ALTER TABLE service_assets ADD COLUMN device_id text CHECK (device_id ~ '^[A-Za-z0-9][A-Za-z0-9:._/-]{0,79}$');
ALTER TABLE service_assets ADD COLUMN last_seen_at timestamptz;
ALTER TABLE service_assets ADD COLUMN health text CHECK (health IN ('OK', 'WARNING', 'FAULT'));
-- When the health was reported, so an older event that arrives late does not overwrite it.
ALTER TABLE service_assets ADD COLUMN health_at timestamptz;
CREATE UNIQUE INDEX service_assets_device_idx ON service_assets (tenant_id, legal_entity_id, device_id)
    WHERE device_id IS NOT NULL;

CREATE TABLE device_events (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    device_id       text           NOT NULL,
    -- Empty when no asset has this device id yet; linked when one is given it.
    asset_id        uuid,
    -- The platform's own id for the event, so one sent twice is kept once.
    external_id     text,
    kind            text           NOT NULL CHECK (kind IN ('HEARTBEAT', 'HEALTH', 'FAULT', 'RECOVERY', 'USAGE')),
    severity        text           NOT NULL DEFAULT 'INFO' CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    code            text,
    message         text,
    -- For usage: what is counted (e.g. weighings, tonnes, transactions) and how many in this event.
    metric          text           CHECK (metric ~ '^[a-z0-9_.-]{1,40}$'),
    value           numeric(18, 3),
    occurred_at     timestamptz    NOT NULL,
    received_at     timestamptz    NOT NULL DEFAULT now(),
    key_id          uuid,
    ticket_id       uuid,
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, asset_id) REFERENCES service_assets (tenant_id, legal_entity_id, id)
        ON DELETE SET NULL (asset_id),
    FOREIGN KEY (tenant_id, legal_entity_id, ticket_id) REFERENCES service_tickets (tenant_id, legal_entity_id, id)
        ON DELETE SET NULL (ticket_id),
    CHECK (kind <> 'USAGE' OR (metric IS NOT NULL AND value IS NOT NULL AND value >= 0))
);
CREATE UNIQUE INDEX device_events_external_idx ON device_events (tenant_id, legal_entity_id, external_id)
    WHERE external_id IS NOT NULL;
CREATE INDEX device_events_asset_idx ON device_events (asset_id, occurred_at DESC);
CREATE INDEX device_events_device_idx ON device_events (legal_entity_id, device_id, occurred_at DESC);
CREATE INDEX device_events_usage_idx ON device_events (asset_id, metric, occurred_at) WHERE kind = 'USAGE';

-- Metered contracts: a usage count billed per period above what the fee includes.
ALTER TABLE service_contracts ADD COLUMN usage_metric text CHECK (usage_metric ~ '^[a-z0-9_.-]{1,40}$');
ALTER TABLE service_contracts ADD COLUMN usage_included numeric(18, 3) NOT NULL DEFAULT 0 CHECK (usage_included >= 0);
ALTER TABLE service_contracts ADD COLUMN usage_rate numeric(18, 4) CHECK (usage_rate >= 0);
ALTER TABLE service_contracts ADD CONSTRAINT service_contracts_usage_check
    CHECK ((usage_metric IS NULL) = (usage_rate IS NULL));

CREATE TABLE service_contract_usage_billings (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    contract_id     uuid           NOT NULL,
    -- Empty when the usage stayed within what the fee includes, so there was nothing to bill.
    invoice_id      uuid,
    period_start    date           NOT NULL,
    period_end      date           NOT NULL,
    metric          text           NOT NULL,
    quantity        numeric(18, 3) NOT NULL,
    included        numeric(18, 3) NOT NULL,
    rate            numeric(18, 4) NOT NULL,
    amount          numeric(18, 2) NOT NULL CHECK (amount >= 0),
    created_by      uuid,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, contract_id) REFERENCES service_contracts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, invoice_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    UNIQUE (contract_id, period_start),
    CHECK (period_end >= period_start),
    CHECK ((invoice_id IS NULL) = (amount = 0))
);

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['integration_keys', 'device_events', 'service_contract_usage_billings'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

CREATE POLICY integration_key_lookup ON integration_keys FOR SELECT
    USING (prefix = current_setting('app.integration_key_prefix', true));

GRANT SELECT, INSERT, UPDATE ON integration_keys, device_events, service_contract_usage_billings TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['integrations.manage']);
