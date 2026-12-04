-- After-sales, part 3: planned maintenance, calibration and legal verification, and returns.
--
-- A maintenance plan says that an asset needs something done every so many months:
-- preventive maintenance, calibration, or Weights and Measures verification. Plans due are
-- scheduled as visits; completing a visit records what was found and moves the plan's next
-- due date on from the day the work was done.
--
-- A return (RMA) tracks a faulty unit taken back from a customer: sent to the supplier,
-- repaired, replaced or rejected, and given back. While it is away its asset shows as under
-- repair.

CREATE TABLE maintenance_plans (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    asset_id        uuid        NOT NULL,
    contract_id     uuid,
    kind            text        NOT NULL DEFAULT 'PREVENTIVE' CHECK (kind IN ('PREVENTIVE', 'CALIBRATION', 'VERIFICATION')),
    title           text        NOT NULL CHECK (length(trim(title)) > 0),
    interval_months integer     NOT NULL CHECK (interval_months BETWEEN 1 AND 120),
    next_due        date        NOT NULL,
    last_done       date,
    -- What to check, one item per line; copied to each visit.
    checklist       text,
    is_active       boolean     NOT NULL DEFAULT true,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, asset_id) REFERENCES service_assets (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, contract_id) REFERENCES service_contracts (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, id)
);
CREATE INDEX maintenance_plans_due_idx ON maintenance_plans (legal_entity_id, next_due) WHERE is_active;
CREATE INDEX maintenance_plans_asset_idx ON maintenance_plans (asset_id);

CREATE TABLE maintenance_visits (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid          NOT NULL,
    legal_entity_id uuid          NOT NULL,
    number          text          NOT NULL,
    plan_id         uuid,
    asset_id        uuid          NOT NULL,
    contract_id     uuid,
    kind            text          NOT NULL CHECK (kind IN ('PREVENTIVE', 'CALIBRATION', 'VERIFICATION')),
    title           text          NOT NULL CHECK (length(trim(title)) > 0),
    scheduled_for   date          NOT NULL,
    assigned_to     uuid,
    status          text          NOT NULL DEFAULT 'SCHEDULED' CHECK (status IN ('SCHEDULED', 'DONE', 'CANCELLED')),
    checklist       text,
    done_on         date,
    -- PASS, FAIL (needs follow-up) or ADJUSTED (out of tolerance, put right on the visit).
    result          text          CHECK (result IN ('PASS', 'FAIL', 'ADJUSTED')),
    findings        text,
    -- The calibration or verification certificate or sticker number.
    certificate_ref text,
    hours           numeric(6, 2) CHECK (hours > 0),
    completed_by    uuid,
    created_by      uuid,
    created_at      timestamptz   NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, plan_id) REFERENCES maintenance_plans (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, asset_id) REFERENCES service_assets (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, contract_id) REFERENCES service_contracts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, assigned_to) REFERENCES staff (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK ((status = 'DONE') = (done_on IS NOT NULL AND result IS NOT NULL))
);
CREATE INDEX maintenance_visits_list_idx ON maintenance_visits (legal_entity_id, status, scheduled_for);
CREATE INDEX maintenance_visits_asset_idx ON maintenance_visits (asset_id);
-- At most one visit waiting to be done per plan.
CREATE UNIQUE INDEX maintenance_visits_one_open ON maintenance_visits (plan_id) WHERE status = 'SCHEDULED';

CREATE TABLE service_returns (
    id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id          uuid        NOT NULL,
    legal_entity_id    uuid        NOT NULL,
    number             text        NOT NULL,
    customer_id        uuid        NOT NULL,
    asset_id           uuid,
    ticket_id          uuid,
    item               text        NOT NULL CHECK (length(trim(item)) > 0),
    serial             text,
    fault              text        NOT NULL CHECK (length(trim(fault)) > 0),
    under_warranty     boolean     NOT NULL DEFAULT false,
    supplier_id        uuid,
    -- The supplier's own RMA or case number, and the courier waybill.
    supplier_ref       text,
    waybill            text,
    status             text        NOT NULL DEFAULT 'RECEIVED'
                       CHECK (status IN ('RECEIVED', 'AT_SUPPLIER', 'REPAIRED', 'REPLACED', 'REJECTED', 'RETURNED',
                                         'CLOSED')),
    received_on        date        NOT NULL,
    sent_on            date,
    outcome_on         date,
    replacement_serial text,
    returned_on        date,
    notes              text,
    created_by         uuid,
    created_at         timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES customers (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, asset_id) REFERENCES service_assets (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, ticket_id) REFERENCES service_tickets (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, supplier_id) REFERENCES suppliers (tenant_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id)
);
CREATE INDEX service_returns_list_idx ON service_returns (legal_entity_id, status);

CREATE TABLE service_return_events (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    return_id       uuid        NOT NULL,
    from_status     text,
    to_status       text,
    note            text,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, return_id) REFERENCES service_returns (tenant_id, legal_entity_id, id)
        ON DELETE CASCADE
);
CREATE INDEX service_return_events_idx ON service_return_events (return_id, id);

ALTER TABLE attachments DROP CONSTRAINT attachments_record_type_check;
ALTER TABLE attachments ADD CONSTRAINT attachments_record_type_check CHECK (record_type IN ('PROJECT', 'TENDER',
    'CUSTOMER', 'SUPPLIER', 'QUOTATION', 'INVOICE', 'PURCHASE_ORDER', 'BILL', 'EMPLOYEE', 'ASSET', 'SERVICE_CONTRACT',
    'TICKET', 'MAINTENANCE_VISIT', 'SERVICE_RETURN'));

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['maintenance_plans', 'maintenance_visits', 'service_returns', 'service_return_events'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE, DELETE ON maintenance_plans, maintenance_visits, service_returns, service_return_events
    TO erp_app;
