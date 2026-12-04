-- After-sales, part 1: the installed base and service contracts.
--
-- The installed base lists what each company has installed and supports at customer sites:
-- cabling, network gear, racks, power and cooling, weighing systems, instruments and
-- software. Assets are added by hand or pulled from a signed project handover (the rack
-- equipment, serial numbers issued to the project and the cabling).
--
-- A service contract (AMC, support, SaaS, hardware as a service, extended warranty) covers
-- some of a customer's assets, sets the response and resolution times the helpdesk works to,
-- and is billed every month, quarter, half year or year. Each period is invoiced once, as a
-- draft sales invoice; a cancelled draft frees its period to be invoiced again.

CREATE TABLE service_assets (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           uuid        NOT NULL,
    legal_entity_id     uuid        NOT NULL,
    number              text        NOT NULL,
    customer_id         uuid        NOT NULL,
    name                text        NOT NULL CHECK (length(trim(name)) > 0),
    category            text        NOT NULL DEFAULT 'OTHER'
                        CHECK (category IN ('CABLING', 'NETWORK', 'SERVER', 'RACK', 'POWER', 'COOLING', 'SECURITY',
                                            'WEIGHING', 'INSTRUMENT', 'SOFTWARE', 'OTHER')),
    -- Where it is: the customer's site, and the room, rack or spot on that site.
    site                text,
    location            text,
    manufacturer        text,
    model               text,
    serial              text,
    item_id             uuid,
    serial_id           uuid,
    project_id          uuid,
    handover_id         uuid,
    -- What it was pulled from (a rack, rack item, serial number or a project's cabling), so a
    -- handover pulled twice does not add the same thing twice.
    source_ref          text,
    installed_on        date,
    warranty_until      date,
    status              text        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'UNDER_REPAIR', 'RETIRED')),
    notes               text,
    created_by          uuid,
    created_at          timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES customers (tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, serial_id) REFERENCES serial_numbers (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, handover_id) REFERENCES project_handovers (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, source_ref)
);
CREATE INDEX service_assets_customer_idx ON service_assets (legal_entity_id, customer_id);
CREATE UNIQUE INDEX service_assets_one_per_serial ON service_assets (serial_id) WHERE serial_id IS NOT NULL;

CREATE TABLE service_contracts (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           uuid           NOT NULL,
    legal_entity_id     uuid           NOT NULL,
    number              text           NOT NULL,
    customer_id         uuid           NOT NULL,
    title               text           NOT NULL CHECK (length(trim(title)) > 0),
    kind                text           NOT NULL DEFAULT 'AMC'
                        CHECK (kind IN ('AMC', 'SUPPORT', 'SAAS', 'HAAS', 'WARRANTY')),
    business_line_id    uuid,
    project_id          uuid,
    start_date          date           NOT NULL,
    -- Empty for a contract that runs until it is cancelled.
    end_date            date,
    -- The fee per period, before VAT, in the company's base currency.
    amount              numeric(18, 2) NOT NULL CHECK (amount >= 0),
    tax_code            char(1)        NOT NULL DEFAULT 'B' CHECK (tax_code IN ('A', 'B', 'C', 'D', 'E')),
    frequency           text           NOT NULL DEFAULT 'MONTHLY'
                        CHECK (frequency IN ('MONTHLY', 'QUARTERLY', 'SEMI_ANNUALLY', 'ANNUALLY')),
    -- Support hours: BUSINESS (Monday to Friday 08:00-17:00, not public holidays) or ALWAYS (24/7).
    coverage            text           NOT NULL DEFAULT 'BUSINESS' CHECK (coverage IN ('BUSINESS', 'ALWAYS')),
    -- Hours to respond and to resolve, by ticket priority.
    response_critical   integer        NOT NULL DEFAULT 2 CHECK (response_critical > 0),
    resolve_critical    integer        NOT NULL DEFAULT 8 CHECK (resolve_critical > 0),
    response_high       integer        NOT NULL DEFAULT 4 CHECK (response_high > 0),
    resolve_high        integer        NOT NULL DEFAULT 24 CHECK (resolve_high > 0),
    response_normal     integer        NOT NULL DEFAULT 8 CHECK (response_normal > 0),
    resolve_normal      integer        NOT NULL DEFAULT 72 CHECK (resolve_normal > 0),
    response_low        integer        NOT NULL DEFAULT 24 CHECK (response_low > 0),
    resolve_low         integer        NOT NULL DEFAULT 168 CHECK (resolve_low > 0),
    -- Preventive maintenance visits included each year.
    pm_visits_per_year  integer        NOT NULL DEFAULT 0 CHECK (pm_visits_per_year BETWEEN 0 AND 52),
    status              text           NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED', 'CANCELLED')),
    renewed_from_id     uuid,
    notes               text,
    created_by          uuid,
    created_at          timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES customers (tenant_id, id),
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, renewed_from_id) REFERENCES service_contracts (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK (end_date IS NULL OR end_date >= start_date),
    CHECK (response_critical <= resolve_critical AND response_high <= resolve_high
           AND response_normal <= resolve_normal AND response_low <= resolve_low)
);
CREATE INDEX service_contracts_customer_idx ON service_contracts (legal_entity_id, customer_id);

CREATE TABLE service_contract_assets (
    contract_id     uuid NOT NULL,
    asset_id        uuid NOT NULL,
    tenant_id       uuid NOT NULL,
    legal_entity_id uuid NOT NULL,
    PRIMARY KEY (contract_id, asset_id),
    FOREIGN KEY (tenant_id, legal_entity_id, contract_id) REFERENCES service_contracts (tenant_id, legal_entity_id, id)
        ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, legal_entity_id, asset_id) REFERENCES service_assets (tenant_id, legal_entity_id, id)
);
CREATE INDEX service_contract_assets_asset_idx ON service_contract_assets (asset_id);

CREATE TABLE service_contract_billings (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    contract_id     uuid           NOT NULL,
    invoice_id      uuid           NOT NULL,
    period_start    date           NOT NULL,
    period_end      date           NOT NULL,
    amount          numeric(18, 2) NOT NULL,
    created_by      uuid,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, contract_id) REFERENCES service_contracts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, invoice_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    CHECK (period_end >= period_start)
);
CREATE INDEX service_contract_billings_contract_idx ON service_contract_billings (contract_id, period_end);

-- Files (photos, manuals, contracts) can be kept on assets and contracts.
ALTER TABLE attachments DROP CONSTRAINT attachments_record_type_check;
ALTER TABLE attachments ADD CONSTRAINT attachments_record_type_check CHECK (record_type IN ('PROJECT', 'TENDER',
    'CUSTOMER', 'SUPPLIER', 'QUOTATION', 'INVOICE', 'PURCHASE_ORDER', 'BILL', 'EMPLOYEE', 'ASSET', 'SERVICE_CONTRACT'));

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['service_assets', 'service_contracts', 'service_contract_assets',
                             'service_contract_billings'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE, DELETE ON service_assets, service_contracts, service_contract_assets,
    service_contract_billings TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['service.read', 'service.manage']);
SELECT migration_grant_role_permissions('VIEWER', ARRAY['service.read']);
