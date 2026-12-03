-- Project billing and software delivery.
--
-- A project is billed in up to three ways, each producing a draft sales invoice on the
-- project for someone in sales to check and post:
--   * milestones: fixed amounts invoiced when a stage of the work is delivered and accepted;
--   * retainers: a fixed fee per month or quarter (support and maintenance contracts);
--   * time and materials: approved, billable hours at each person's charge rate.
-- Every invoice raised this way is recorded in project_billings. A draft that is cancelled
-- frees its milestone, period or hours to be invoiced again.
--
-- Software projects (Millenium) also run in sprints; hours can be booked to a sprint.

CREATE TABLE project_milestones (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    project_id      uuid           NOT NULL,
    seq             integer        NOT NULL,
    name            text           NOT NULL CHECK (length(trim(name)) > 0),
    description     text,
    due_date        date,
    -- Before VAT, in the company's base currency.
    amount          numeric(18, 2) NOT NULL CHECK (amount > 0),
    tax_code        char(1)        NOT NULL DEFAULT 'B' CHECK (tax_code IN ('A', 'B', 'C', 'D', 'E')),
    -- PENDING: work under way. READY: delivered and accepted, may be invoiced.
    status          text           NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'READY')),
    accepted_on     date,
    acceptance_note text,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, id)
);
CREATE INDEX project_milestones_project_idx ON project_milestones (project_id, seq);

CREATE TABLE project_retainers (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    project_id      uuid           NOT NULL,
    description     text           NOT NULL CHECK (length(trim(description)) > 0),
    -- Per period, before VAT, in the company's base currency.
    amount          numeric(18, 2) NOT NULL CHECK (amount > 0),
    tax_code        char(1)        NOT NULL DEFAULT 'B' CHECK (tax_code IN ('A', 'B', 'C', 'D', 'E')),
    frequency       text           NOT NULL DEFAULT 'MONTHLY' CHECK (frequency IN ('MONTHLY', 'QUARTERLY', 'ANNUALLY')),
    start_date      date           NOT NULL,
    end_date        date,
    -- Hours of support included in the fee each period, for reporting.
    included_hours  numeric(7, 2)  CHECK (included_hours >= 0),
    is_active       boolean        NOT NULL DEFAULT true,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK (end_date IS NULL OR end_date >= start_date)
);

CREATE TABLE project_billings (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    project_id      uuid           NOT NULL,
    kind            text           NOT NULL CHECK (kind IN ('MILESTONE', 'RETAINER', 'TIME')),
    invoice_id      uuid           NOT NULL,
    milestone_id    uuid,
    retainer_id     uuid,
    period_start    date,
    period_end      date,
    amount          numeric(18, 2) NOT NULL,
    created_by      uuid,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, invoice_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, milestone_id) REFERENCES project_milestones (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, retainer_id) REFERENCES project_retainers (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK ((kind = 'MILESTONE') = (milestone_id IS NOT NULL)),
    CHECK ((kind = 'RETAINER') = (retainer_id IS NOT NULL)),
    CHECK (kind = 'MILESTONE' OR (period_start IS NOT NULL AND period_end IS NOT NULL))
);
CREATE INDEX project_billings_project_idx ON project_billings (project_id);

CREATE TABLE project_sprints (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        uuid           NOT NULL,
    legal_entity_id  uuid           NOT NULL,
    project_id       uuid           NOT NULL,
    number           integer        NOT NULL,
    name             text           NOT NULL CHECK (length(trim(name)) > 0),
    goal             text,
    start_date       date           NOT NULL,
    end_date         date           NOT NULL,
    status           text           NOT NULL DEFAULT 'PLANNED' CHECK (status IN ('PLANNED', 'ACTIVE', 'COMPLETED')),
    planned_points   integer        CHECK (planned_points >= 0),
    completed_points integer        CHECK (completed_points >= 0),
    review_notes     text,
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    UNIQUE (project_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK (end_date >= start_date)
);

ALTER TABLE timesheet_entries
    ADD COLUMN sprint_id  uuid,
    ADD COLUMN billing_id uuid,
    ADD CONSTRAINT timesheet_entries_sprint_fk FOREIGN KEY (tenant_id, legal_entity_id, sprint_id)
        REFERENCES project_sprints (tenant_id, legal_entity_id, id),
    ADD CONSTRAINT timesheet_entries_billing_fk FOREIGN KEY (tenant_id, legal_entity_id, billing_id)
        REFERENCES project_billings (tenant_id, legal_entity_id, id);
CREATE INDEX timesheet_entries_billing_idx ON timesheet_entries (billing_id) WHERE billing_id IS NOT NULL;

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['project_milestones', 'project_retainers', 'project_billings', 'project_sprints'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE, DELETE ON project_milestones, project_retainers, project_sprints TO erp_app;
GRANT SELECT, INSERT ON project_billings TO erp_app;
