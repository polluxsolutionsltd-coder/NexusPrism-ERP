-- Department roles with a clear description of what each may do, roles administrators can
-- create and edit, and HR approval for employee record changes made by people outside HR.
-- The department roles themselves are added to existing organisations by the Java migration
-- V23 (db.migration.V23__department_roles), from the same list new organisations get.

ALTER TABLE roles ADD COLUMN description text;

-- Administrators may remove roles they created (never the built-in ones; the app checks).
GRANT DELETE ON roles TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['roles.manage', 'hr.request']);

-- ---------------------------------------------------------------------------
-- A change to an employee record proposed by someone outside HR. Nothing changes on the
-- employee until someone with HR rights approves it.
-- ---------------------------------------------------------------------------
CREATE TABLE employee_change_requests (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    staff_id        uuid        NOT NULL,
    -- The whole record as proposed, and as it was when the request was made.
    proposed        jsonb       NOT NULL,
    previous        jsonb       NOT NULL,
    reason          text        NOT NULL CHECK (length(trim(reason)) > 0),
    status          text        NOT NULL DEFAULT 'PENDING'
                    CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
    requested_by    uuid        NOT NULL,
    requested_at    timestamptz NOT NULL DEFAULT now(),
    decided_by      uuid,
    decided_at      timestamptz,
    decision_note   text,
    FOREIGN KEY (tenant_id, legal_entity_id, staff_id) REFERENCES staff (tenant_id, legal_entity_id, id)
        ON DELETE CASCADE
);
CREATE INDEX employee_change_requests_idx ON employee_change_requests (legal_entity_id, status, requested_at DESC);

ALTER TABLE employee_change_requests ENABLE ROW LEVEL SECURITY;
ALTER TABLE employee_change_requests FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON employee_change_requests USING (tenant_id = app_current_tenant())
    WITH CHECK (tenant_id = app_current_tenant());

GRANT SELECT, INSERT, UPDATE ON employee_change_requests TO erp_app;
