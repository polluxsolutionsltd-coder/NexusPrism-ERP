-- Tenders and projects.
--
-- A tender follows a bid from the opportunity through the bidding stages to its result.
-- When it is lost (or not bid, or cancelled by the buyer) the stage it reached stays on the
-- record with the reason and notes. When it is won it becomes a project.
--
-- A project is a company idea (starting at idea or proof of concept, including bespoke
-- hardware prototypes), a job a customer brought in, or a won tender. Projects move through
-- stages to handover and support, and can be put on hold, completed or stopped; a stopped
-- project keeps the stage it reached and why it stopped.
--
-- Quotations, invoices, credit notes, purchase orders and bills can belong to a project, so
-- the project shows what it has invoiced, what it has cost and the commission it carries.

-- ---------------------------------------------------------------------------
-- Projects
-- ---------------------------------------------------------------------------
CREATE TABLE projects (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        uuid           NOT NULL,
    legal_entity_id  uuid           NOT NULL,
    number           text           NOT NULL,
    name             text           NOT NULL CHECK (length(trim(name)) > 0),
    description      text,
    -- INTERNAL: a company idea. CUSTOMER: brought in by a customer. TENDER: a won tender.
    origin           text           NOT NULL CHECK (origin IN ('INTERNAL', 'CUSTOMER', 'TENDER')),
    customer_id      uuid,
    tender_id        uuid,
    business_line_id uuid,
    stage            text           NOT NULL CHECK (stage IN (
                         'IDEA', 'PROOF_OF_CONCEPT', 'PROTOTYPE', 'PILOT',
                         'PROPOSAL', 'DESIGN', 'PROCUREMENT', 'IMPLEMENTATION', 'TESTING', 'HANDOVER',
                         'SUPPORT')),
    status           text           NOT NULL DEFAULT 'ACTIVE'
                     CHECK (status IN ('ACTIVE', 'ON_HOLD', 'COMPLETED', 'STOPPED')),
    -- Why a project stopped; the stage column keeps the stage it reached.
    stop_reason      text CHECK (stop_reason IN ('NOT_FEASIBLE', 'FUNDING', 'CUSTOMER_DECLINED',
                         'LOST_TO_COMPETITOR', 'PRICE', 'PRIORITIES', 'OTHER')),
    outcome_notes    text,
    manager          text,
    start_date       date,
    target_date      date,
    closed_date      date,
    -- Last day of support or warranty after handover.
    support_until    date,
    -- In the company's base currency.
    contract_value   numeric(18, 2) CHECK (contract_value >= 0),
    budget           numeric(18, 2) CHECK (budget >= 0),
    created_by       uuid,
    created_at       timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES customers (tenant_id, id),
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, id),
    CHECK (origin = 'INTERNAL' OR customer_id IS NOT NULL),
    CHECK ((origin = 'TENDER') = (tender_id IS NOT NULL)),
    CHECK ((status = 'STOPPED') = (stop_reason IS NOT NULL)),
    CHECK (target_date IS NULL OR start_date IS NULL OR target_date >= start_date)
);
CREATE INDEX projects_entity_idx ON projects (legal_entity_id, status);
CREATE INDEX projects_customer_idx ON projects (tenant_id, customer_id);

-- ---------------------------------------------------------------------------
-- Tenders
-- ---------------------------------------------------------------------------
CREATE TABLE tenders (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           uuid           NOT NULL,
    legal_entity_id     uuid           NOT NULL,
    number              text           NOT NULL,
    title               text           NOT NULL CHECK (length(trim(title)) > 0),
    -- The buyer's own tender number, e.g. KPA/123/2026-27.
    tender_ref          text,
    -- The procuring entity: a customer record, or just a name until there is one.
    customer_id         uuid,
    buyer_name          text,
    business_line_id    uuid,
    description         text,
    stage               text           NOT NULL DEFAULT 'OPPORTUNITY' CHECK (stage IN (
                            'OPPORTUNITY', 'BID_DECISION', 'DOCUMENTS', 'CLARIFICATION', 'PREPARATION',
                            'SUBMITTED', 'OPENING', 'EVALUATION', 'AWARD')),
    -- OPEN while bidding; then WON, LOST, NOT_BID (we decided not to bid or withdrew) or
    -- CANCELLED (the buyer cancelled the tender). The stage column keeps the stage reached.
    status              text           NOT NULL DEFAULT 'OPEN'
                        CHECK (status IN ('OPEN', 'WON', 'LOST', 'NOT_BID', 'CANCELLED')),
    closing_date        date,
    site_visit_date     date,
    currency            char(3)        NOT NULL,
    estimated_value     numeric(18, 2) CHECK (estimated_value >= 0),
    bid_amount          numeric(18, 2) CHECK (bid_amount >= 0),
    bid_security_amount numeric(18, 2) CHECK (bid_security_amount >= 0),
    bid_security_expiry date,
    -- The quotation that prices the bid.
    quotation_id        uuid,
    outcome_reason      text CHECK (outcome_reason IN ('PRICE', 'TECHNICAL', 'DOCUMENTS', 'EXPERIENCE',
                            'LATE_SUBMISSION', 'BID_SECURITY', 'CAPACITY', 'BUYER_CANCELLED', 'NOT_PURSUED',
                            'OTHER')),
    outcome_notes       text,
    outcome_date        date,
    winning_bidder      text,
    winning_amount      numeric(18, 2) CHECK (winning_amount >= 0),
    project_id          uuid,
    created_by          uuid,
    created_at          timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES customers (tenant_id, id),
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    FOREIGN KEY (tenant_id, quotation_id) REFERENCES quotations (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, id),
    CHECK (customer_id IS NOT NULL OR length(trim(coalesce(buyer_name, ''))) > 0),
    CHECK (status IN ('OPEN', 'WON') OR outcome_reason IS NOT NULL),
    CHECK (status <> 'WON' OR project_id IS NOT NULL)
);
CREATE INDEX tenders_entity_idx ON tenders (legal_entity_id, status);

ALTER TABLE projects
    ADD CONSTRAINT projects_tender_fk FOREIGN KEY (tenant_id, legal_entity_id, tender_id)
        REFERENCES tenders (tenant_id, legal_entity_id, id);
CREATE UNIQUE INDEX projects_one_per_tender ON projects (tender_id) WHERE tender_id IS NOT NULL;

-- ---------------------------------------------------------------------------
-- History: stage moves, results and notes, newest last
-- ---------------------------------------------------------------------------
CREATE TABLE tender_events (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    tender_id       uuid        NOT NULL,
    -- CREATED, STAGE, RESULT, REOPENED or NOTE.
    kind            text        NOT NULL CHECK (kind IN ('CREATED', 'STAGE', 'RESULT', 'REOPENED', 'NOTE')),
    from_stage      text,
    to_stage        text,
    status          text,
    note            text,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, tender_id) REFERENCES tenders (tenant_id, legal_entity_id, id)
);
CREATE INDEX tender_events_tender_idx ON tender_events (tender_id, id);

CREATE TABLE project_events (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    project_id      uuid        NOT NULL,
    -- CREATED, STAGE, STATUS or NOTE.
    kind            text        NOT NULL CHECK (kind IN ('CREATED', 'STAGE', 'STATUS', 'NOTE')),
    from_stage      text,
    to_stage        text,
    status          text,
    note            text,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id)
);
CREATE INDEX project_events_project_idx ON project_events (project_id, id);

-- ---------------------------------------------------------------------------
-- Documents that belong to a project. The project must be in the document's company.
-- ---------------------------------------------------------------------------
ALTER TABLE quotations
    ADD COLUMN project_id uuid,
    ADD CONSTRAINT quotations_project_fk FOREIGN KEY (tenant_id, legal_entity_id, project_id)
        REFERENCES projects (tenant_id, legal_entity_id, id);
ALTER TABLE sales_invoices
    ADD COLUMN project_id uuid,
    ADD CONSTRAINT sales_invoices_project_fk FOREIGN KEY (tenant_id, legal_entity_id, project_id)
        REFERENCES projects (tenant_id, legal_entity_id, id);
ALTER TABLE purchase_orders
    ADD COLUMN project_id uuid,
    ADD CONSTRAINT purchase_orders_project_fk FOREIGN KEY (tenant_id, legal_entity_id, project_id)
        REFERENCES projects (tenant_id, legal_entity_id, id);
ALTER TABLE supplier_bills
    ADD COLUMN project_id uuid,
    ADD CONSTRAINT supplier_bills_project_fk FOREIGN KEY (tenant_id, legal_entity_id, project_id)
        REFERENCES projects (tenant_id, legal_entity_id, id);

CREATE INDEX quotations_project_idx ON quotations (project_id) WHERE project_id IS NOT NULL;
CREATE INDEX sales_invoices_project_idx ON sales_invoices (project_id) WHERE project_id IS NOT NULL;
CREATE INDEX purchase_orders_project_idx ON purchase_orders (project_id) WHERE project_id IS NOT NULL;
CREATE INDEX supplier_bills_project_idx ON supplier_bills (project_id) WHERE project_id IS NOT NULL;

-- An invoice made from a quotation, or a credit note of an invoice, takes its project; so
-- does a bill made from a purchase order. Posted documents may still be moved to a project:
-- the freeze triggers guard the amounts, not the project.
CREATE FUNCTION sales_invoice_project_default() RETURNS trigger
    LANGUAGE plpgsql
AS $$
BEGIN
    IF NEW.project_id IS NULL AND NEW.original_invoice_id IS NOT NULL THEN
        SELECT project_id INTO NEW.project_id FROM sales_invoices WHERE id = NEW.original_invoice_id;
    END IF;
    IF NEW.project_id IS NULL AND NEW.quotation_id IS NOT NULL THEN
        SELECT project_id INTO NEW.project_id FROM quotations
         WHERE id = NEW.quotation_id AND legal_entity_id = NEW.legal_entity_id;
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER sales_invoice_project_default BEFORE INSERT ON sales_invoices
    FOR EACH ROW EXECUTE FUNCTION sales_invoice_project_default();

CREATE FUNCTION supplier_bill_project_default() RETURNS trigger
    LANGUAGE plpgsql
AS $$
BEGIN
    IF NEW.project_id IS NULL AND NEW.purchase_order_id IS NOT NULL THEN
        SELECT project_id INTO NEW.project_id FROM purchase_orders WHERE id = NEW.purchase_order_id;
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER supplier_bill_project_default BEFORE INSERT ON supplier_bills
    FOR EACH ROW EXECUTE FUNCTION supplier_bill_project_default();

-- ---------------------------------------------------------------------------
-- Row-level security, grants and permissions
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['projects', 'tenders', 'tender_events', 'project_events'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE ON projects, tenders TO erp_app;
-- The history is a record: added to, never edited.
GRANT SELECT, INSERT ON tender_events, project_events TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['projects.read', 'projects.manage']);
SELECT migration_grant_role_permissions('VIEWER', ARRAY['projects.read']);
