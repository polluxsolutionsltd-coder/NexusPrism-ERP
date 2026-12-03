-- Project delivery: bills of quantities, material requisitions, staff and timesheets.
--
-- A project's BOQ is its budget line by line: materials, labour, subcontract and other
-- costs, each with a cost and a selling price. Site teams ask the store for materials with a
-- requisition; once approved, the store issues against it and the issue is a normal stock
-- issue to the project. Staff record their hours on projects; approved hours are costed at
-- the person's cost rate. Job costing compares the BOQ with what was issued, billed and
-- worked.

-- ---------------------------------------------------------------------------
-- Staff: the people who book time, with their hourly cost and charge-out rates.
-- ---------------------------------------------------------------------------
CREATE TABLE staff (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    code            text           NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9_.-]{0,19}$'),
    name            text           NOT NULL CHECK (length(trim(name)) > 0),
    job_title       text,
    -- Per hour, in the company's base currency: what an hour costs the company...
    cost_rate       numeric(18, 2) NOT NULL CHECK (cost_rate >= 0),
    -- ...and what it is charged to a customer at, when billed by the hour.
    charge_rate     numeric(18, 2) CHECK (charge_rate >= 0),
    -- The sign-in that records time as this person, if any.
    user_id         uuid,
    is_active       boolean        NOT NULL DEFAULT true,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id),
    UNIQUE (tenant_id, legal_entity_id, code),
    UNIQUE (tenant_id, legal_entity_id, id)
);
CREATE UNIQUE INDEX staff_user_idx ON staff (legal_entity_id, user_id) WHERE user_id IS NOT NULL;

-- ---------------------------------------------------------------------------
-- Bill of quantities
-- ---------------------------------------------------------------------------
CREATE TABLE project_boq_lines (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    project_id      uuid           NOT NULL,
    line_no         integer        NOT NULL,
    -- A heading the line sits under, e.g. "Level 2 cabling" or "Core switching".
    section         text,
    kind            text           NOT NULL CHECK (kind IN ('MATERIAL', 'LABOUR', 'SUBCONTRACT', 'EQUIPMENT', 'OTHER')),
    item_id         uuid,
    description     text           NOT NULL CHECK (length(trim(description)) > 0),
    unit            text           NOT NULL DEFAULT 'pcs',
    quantity        numeric(18, 3) NOT NULL CHECK (quantity > 0),
    unit_cost       numeric(18, 4) NOT NULL DEFAULT 0 CHECK (unit_cost >= 0),
    unit_price      numeric(18, 4) NOT NULL DEFAULT 0 CHECK (unit_price >= 0),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    UNIQUE (project_id, line_no) DEFERRABLE INITIALLY DEFERRED,
    UNIQUE (tenant_id, project_id, id)
);

-- ---------------------------------------------------------------------------
-- Material requisitions
-- ---------------------------------------------------------------------------
CREATE TABLE material_requisitions (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    number          text        NOT NULL,
    project_id      uuid        NOT NULL,
    -- The store or van asked to supply it.
    warehouse_id    uuid        NOT NULL,
    needed_by       date,
    status          text        NOT NULL DEFAULT 'SUBMITTED'
                    CHECK (status IN ('SUBMITTED', 'APPROVED', 'PARTLY_ISSUED', 'ISSUED', 'REJECTED', 'CANCELLED')),
    notes           text,
    decision_note   text,
    requested_by    uuid,
    requested_at    timestamptz NOT NULL DEFAULT now(),
    decided_by      uuid,
    decided_at      timestamptz,
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, warehouse_id) REFERENCES warehouses (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id)
);
CREATE INDEX material_requisitions_project_idx ON material_requisitions (project_id);

CREATE TABLE material_requisition_lines (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    requisition_id  uuid           NOT NULL,
    line_no         integer        NOT NULL,
    item_id         uuid           NOT NULL,
    boq_line_id     bigint,
    quantity        numeric(18, 3) NOT NULL CHECK (quantity > 0),
    issued          numeric(18, 3) NOT NULL DEFAULT 0 CHECK (issued >= 0),
    FOREIGN KEY (tenant_id, legal_entity_id, requisition_id) REFERENCES material_requisitions (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    FOREIGN KEY (boq_line_id) REFERENCES project_boq_lines (id),
    UNIQUE (requisition_id, line_no),
    CHECK (issued <= quantity)
);

ALTER TABLE stock_documents
    ADD COLUMN requisition_id uuid,
    ADD CONSTRAINT stock_documents_requisition_fk FOREIGN KEY (tenant_id, legal_entity_id, requisition_id)
        REFERENCES material_requisitions (tenant_id, legal_entity_id, id);

-- ---------------------------------------------------------------------------
-- Timesheets: one row per person, project and day.
-- ---------------------------------------------------------------------------
CREATE TABLE timesheet_entries (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    staff_id        uuid           NOT NULL,
    project_id      uuid           NOT NULL,
    boq_line_id     bigint,
    work_date       date           NOT NULL,
    hours           numeric(5, 2)  NOT NULL CHECK (hours > 0 AND hours <= 24),
    description     text,
    billable        boolean        NOT NULL DEFAULT true,
    status          text           NOT NULL DEFAULT 'SUBMITTED' CHECK (status IN ('SUBMITTED', 'APPROVED', 'REJECTED')),
    -- The person's rates when the hours were approved; cost is hours at the cost rate.
    cost_rate       numeric(18, 2) NOT NULL,
    charge_rate     numeric(18, 2),
    cost            numeric(18, 2) NOT NULL,
    decision_note   text,
    created_by      uuid,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    decided_by      uuid,
    decided_at      timestamptz,
    FOREIGN KEY (tenant_id, legal_entity_id, staff_id) REFERENCES staff (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    FOREIGN KEY (boq_line_id) REFERENCES project_boq_lines (id)
);
CREATE INDEX timesheet_entries_project_idx ON timesheet_entries (project_id, work_date);
CREATE INDEX timesheet_entries_staff_idx ON timesheet_entries (staff_id, work_date);

-- ---------------------------------------------------------------------------
-- Row-level security, grants and permissions
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['staff', 'project_boq_lines', 'material_requisitions', 'material_requisition_lines',
                             'timesheet_entries'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE ON staff, material_requisitions, material_requisition_lines TO erp_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON project_boq_lines, timesheet_entries TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['projects.approve', 'timesheets.record']);
