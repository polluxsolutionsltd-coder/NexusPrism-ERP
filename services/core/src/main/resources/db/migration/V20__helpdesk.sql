-- After-sales, part 2: the helpdesk.
--
-- A ticket is a fault, request or question from a customer, usually about an asset. When the
-- asset is on a live service contract, the contract's response and resolution times and
-- support hours apply; otherwise the defaults do, in business hours. The clock starts when the
-- ticket is logged and stops for the resolution target while the ticket waits on the
-- customer. Each update can carry a note, time spent, a new status and a new assignee.

CREATE TABLE service_tickets (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         uuid          NOT NULL,
    legal_entity_id   uuid          NOT NULL,
    number            text          NOT NULL,
    customer_id       uuid          NOT NULL,
    asset_id          uuid,
    contract_id       uuid,
    subject           text          NOT NULL CHECK (length(trim(subject)) > 0),
    description       text,
    kind              text          NOT NULL DEFAULT 'FAULT' CHECK (kind IN ('FAULT', 'REQUEST', 'QUESTION', 'CHANGE')),
    priority          text          NOT NULL DEFAULT 'NORMAL' CHECK (priority IN ('CRITICAL', 'HIGH', 'NORMAL', 'LOW')),
    channel           text          NOT NULL DEFAULT 'PHONE'
                      CHECK (channel IN ('PHONE', 'EMAIL', 'WHATSAPP', 'SITE', 'MONITORING', 'OTHER')),
    reported_by       text,
    reporter_contact  text,
    status            text          NOT NULL DEFAULT 'NEW'
                      CHECK (status IN ('NEW', 'IN_PROGRESS', 'WAITING', 'RESOLVED', 'CLOSED', 'CANCELLED')),
    assigned_to       uuid,
    -- The SLA in force when logged: support hours and the hours allowed.
    coverage          text          NOT NULL CHECK (coverage IN ('BUSINESS', 'ALWAYS')),
    response_hours    integer       NOT NULL,
    resolve_hours     integer       NOT NULL,
    opened_at         timestamptz   NOT NULL DEFAULT now(),
    response_due_at   timestamptz   NOT NULL,
    resolve_due_at    timestamptz   NOT NULL,
    first_response_at timestamptz,
    -- While WAITING on the customer, when the wait began; and the covered minutes spent
    -- waiting so far, which push the resolution deadline back.
    waiting_since     timestamptz,
    paused_minutes    integer       NOT NULL DEFAULT 0,
    resolved_at       timestamptz,
    closed_at         timestamptz,
    resolution        text,
    created_by        uuid,
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES customers (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, asset_id) REFERENCES service_assets (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, contract_id) REFERENCES service_contracts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, assigned_to) REFERENCES staff (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK ((status = 'WAITING') = (waiting_since IS NOT NULL)),
    CHECK (status NOT IN ('RESOLVED', 'CLOSED') OR (resolved_at IS NOT NULL AND resolution IS NOT NULL))
);
CREATE INDEX service_tickets_open_idx ON service_tickets (legal_entity_id, status, resolve_due_at);
CREATE INDEX service_tickets_asset_idx ON service_tickets (asset_id);
CREATE INDEX service_tickets_contract_idx ON service_tickets (contract_id);

CREATE TABLE service_ticket_updates (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid          NOT NULL,
    legal_entity_id uuid          NOT NULL,
    ticket_id       uuid          NOT NULL,
    note            text,
    -- Hours worked on the ticket in this update.
    hours           numeric(6, 2) CHECK (hours > 0 AND hours <= 24),
    from_status     text,
    to_status       text,
    assigned_to     uuid,
    created_by      uuid,
    created_at      timestamptz   NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, ticket_id) REFERENCES service_tickets (tenant_id, legal_entity_id, id)
        ON DELETE CASCADE
);
CREATE INDEX service_ticket_updates_ticket_idx ON service_ticket_updates (ticket_id, id);

ALTER TABLE attachments DROP CONSTRAINT attachments_record_type_check;
ALTER TABLE attachments ADD CONSTRAINT attachments_record_type_check CHECK (record_type IN ('PROJECT', 'TENDER',
    'CUSTOMER', 'SUPPLIER', 'QUOTATION', 'INVOICE', 'PURCHASE_ORDER', 'BILL', 'EMPLOYEE', 'ASSET', 'SERVICE_CONTRACT',
    'TICKET'));

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['service_tickets', 'service_ticket_updates'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE, DELETE ON service_tickets, service_ticket_updates TO erp_app;
