-- The offline field app. A technician's phone queues work while out of signal and sends it
-- when it reconnects; each queued action carries an id made on the phone, so an action sent
-- twice (a dropped connection, a retry) is applied once.

CREATE TABLE field_sync_actions (
    tenant_id       uuid        NOT NULL,
    client_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    user_id         uuid        NOT NULL,
    kind            text        NOT NULL CHECK (kind IN ('TICKET_UPDATE', 'VISIT_COMPLETE')),
    target_id       uuid        NOT NULL,
    -- When the technician did it on the phone, and when it reached the server.
    occurred_at     timestamptz NOT NULL,
    received_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, client_id),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id)
);
CREATE INDEX field_sync_actions_user_idx ON field_sync_actions (user_id, received_at DESC);

ALTER TABLE field_sync_actions ENABLE ROW LEVEL SECURITY;
ALTER TABLE field_sync_actions FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON field_sync_actions USING (tenant_id = app_current_tenant())
    WITH CHECK (tenant_id = app_current_tenant());
GRANT SELECT, INSERT ON field_sync_actions TO erp_app;

-- Ticket updates made in the field keep the time they were made on the phone.
ALTER TABLE service_ticket_updates ADD COLUMN from_field boolean NOT NULL DEFAULT false;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['service.field']);
SELECT migration_grant_role_permissions('SERVICE_MANAGER', ARRAY['service.field']);
