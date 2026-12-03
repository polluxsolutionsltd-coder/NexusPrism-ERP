-- Business lines on documents, and commissions for people who introduce business.
--
-- Every quotation, invoice, receipt, purchase order, bill and payment can name the business
-- line it belongs to. Lines without their own business line take the document's, so the
-- journal and the profit and loss split by business line follow the document.
--
-- Commission agents (introducers) are paid as suppliers, so their commission goes through
-- an ordinary supplier bill and payment, with withholding tax and a payment voucher.
-- An agreement says what an agent earns on a customer's invoices: a percentage of the
-- invoice before VAT, or a fixed amount per invoice; once, or on every invoice for as long
-- as the business keeps billing. It falls due when the invoice is posted, or as the
-- customer pays it.

-- ---------------------------------------------------------------------------
-- Business line on document headers
-- ---------------------------------------------------------------------------
ALTER TABLE quotations
    ADD COLUMN business_line_id uuid,
    ADD CONSTRAINT quotations_business_line_fk FOREIGN KEY (tenant_id, business_line_id)
        REFERENCES business_lines (tenant_id, id);
ALTER TABLE sales_invoices
    ADD COLUMN business_line_id uuid,
    ADD CONSTRAINT sales_invoices_business_line_fk FOREIGN KEY (tenant_id, business_line_id)
        REFERENCES business_lines (tenant_id, id);
ALTER TABLE customer_receipts
    ADD COLUMN business_line_id uuid,
    ADD CONSTRAINT customer_receipts_business_line_fk FOREIGN KEY (tenant_id, business_line_id)
        REFERENCES business_lines (tenant_id, id);
ALTER TABLE purchase_orders
    ADD COLUMN business_line_id uuid,
    ADD CONSTRAINT purchase_orders_business_line_fk FOREIGN KEY (tenant_id, business_line_id)
        REFERENCES business_lines (tenant_id, id);
ALTER TABLE supplier_bills
    ADD COLUMN business_line_id uuid,
    ADD CONSTRAINT supplier_bills_business_line_fk FOREIGN KEY (tenant_id, business_line_id)
        REFERENCES business_lines (tenant_id, id);
ALTER TABLE supplier_payments
    ADD COLUMN business_line_id uuid,
    ADD CONSTRAINT supplier_payments_business_line_fk FOREIGN KEY (tenant_id, business_line_id)
        REFERENCES business_lines (tenant_id, id);

CREATE INDEX quotations_business_line_idx ON quotations (legal_entity_id, business_line_id);
CREATE INDEX sales_invoices_business_line_idx ON sales_invoices (legal_entity_id, business_line_id);
CREATE INDEX customer_receipts_business_line_idx ON customer_receipts (legal_entity_id, business_line_id);
CREATE INDEX purchase_orders_business_line_idx ON purchase_orders (legal_entity_id, business_line_id);
CREATE INDEX supplier_bills_business_line_idx ON supplier_bills (legal_entity_id, business_line_id);
CREATE INDEX supplier_payments_business_line_idx ON supplier_payments (legal_entity_id, business_line_id);

-- Existing documents whose lines all share one business line take it as theirs.
-- Row-level security is forced, so this runs once per tenant.
DO $$
DECLARE
    t record;
BEGIN
    FOR t IN SELECT id FROM tenants LOOP
        PERFORM set_config('app.current_tenant_id', t.id::text, true);
        UPDATE quotations d SET business_line_id = s.bl
          FROM (SELECT quotation_id AS doc, (array_agg(business_line_id))[1] AS bl FROM quotation_lines
                GROUP BY quotation_id
                HAVING count(DISTINCT business_line_id) = 1 AND count(business_line_id) = count(*)) s
         WHERE s.doc = d.id;
        UPDATE sales_invoices d SET business_line_id = s.bl
          FROM (SELECT invoice_id AS doc, (array_agg(business_line_id))[1] AS bl FROM sales_invoice_lines
                GROUP BY invoice_id
                HAVING count(DISTINCT business_line_id) = 1 AND count(business_line_id) = count(*)) s
         WHERE s.doc = d.id;
        UPDATE purchase_orders d SET business_line_id = s.bl
          FROM (SELECT purchase_order_id AS doc, (array_agg(business_line_id))[1] AS bl FROM purchase_order_lines
                GROUP BY purchase_order_id
                HAVING count(DISTINCT business_line_id) = 1 AND count(business_line_id) = count(*)) s
         WHERE s.doc = d.id;
        UPDATE supplier_bills d SET business_line_id = s.bl
          FROM (SELECT bill_id AS doc, (array_agg(business_line_id))[1] AS bl FROM supplier_bill_lines
                GROUP BY bill_id
                HAVING count(DISTINCT business_line_id) = 1 AND count(business_line_id) = count(*)) s
         WHERE s.doc = d.id;
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;

-- ---------------------------------------------------------------------------
-- A "Commissions paid" expense account in every company's chart
-- ---------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION seed_default_chart(p_tenant uuid, p_entity uuid) RETURNS void
    LANGUAGE sql
AS $$
    INSERT INTO accounts (tenant_id, legal_entity_id, code, name, type, system_key, is_bank)
    SELECT p_tenant, p_entity, v.code, v.name, v.type, v.system_key, v.is_bank
    FROM (VALUES
        ('1000', 'Cash on hand',                            'ASSET',     'CASH',               true),
        ('1010', 'Bank - KES current account',              'ASSET',     'BANK',               true),
        ('1020', 'Bank - USD account',                      'ASSET',     NULL,                 true),
        ('1030', 'M-PESA paybill',                          'ASSET',     'MPESA',              true),
        ('1100', 'Trade receivables',                       'ASSET',     'AR',                 false),
        ('1150', 'Due from group companies',                'ASSET',     'IC_RECEIVABLE',      false),
        ('1200', 'VAT input',                               'ASSET',     'VAT_INPUT',          false),
        ('1210', 'VAT withheld by customers',               'ASSET',     'WHT_VAT_RECEIVABLE', false),
        ('1220', 'Income tax withheld by customers',        'ASSET',     'WHT_RECEIVABLE',     false),
        ('1300', 'Inventory',                               'ASSET',     'INVENTORY',          false),
        ('1400', 'Prepayments and deposits',                'ASSET',     NULL,                 false),
        ('1500', 'Plant and equipment',                     'ASSET',     NULL,                 false),
        ('1510', 'Motor vehicles',                          'ASSET',     NULL,                 false),
        ('1520', 'Computers and test equipment',            'ASSET',     NULL,                 false),
        ('1590', 'Accumulated depreciation',                'ASSET',     NULL,                 false),
        ('2000', 'Trade payables',                          'LIABILITY', 'AP',                 false),
        ('2050', 'Due to group companies',                  'LIABILITY', 'IC_PAYABLE',         false),
        ('2100', 'VAT output',                              'LIABILITY', 'VAT_OUTPUT',         false),
        ('2110', 'VAT withheld from suppliers',             'LIABILITY', 'WHT_VAT_PAYABLE',    false),
        ('2120', 'Withholding tax payable',                 'LIABILITY', 'WHT_PAYABLE',        false),
        ('2200', 'PAYE payable',                            'LIABILITY', NULL,                 false),
        ('2210', 'NSSF payable',                            'LIABILITY', NULL,                 false),
        ('2220', 'SHIF payable',                            'LIABILITY', NULL,                 false),
        ('2230', 'Housing levy payable',                    'LIABILITY', NULL,                 false),
        ('2300', 'Accrued expenses',                        'LIABILITY', NULL,                 false),
        ('2400', 'Customer deposits',                       'LIABILITY', NULL,                 false),
        ('3000', 'Share capital',                           'EQUITY',    NULL,                 false),
        ('3100', 'Retained earnings',                       'EQUITY',    'RETAINED_EARNINGS',  false),
        ('4000', 'Sales',                                   'INCOME',    'SALES',              false),
        ('4100', 'Support and maintenance income',          'INCOME',    NULL,                 false),
        ('4800', 'Other income',                            'INCOME',    NULL,                 false),
        ('4900', 'Intercompany revenue',                    'INCOME',    'IC_REVENUE',         false),
        ('5000', 'Cost of sales - materials',               'EXPENSE',   'COST_OF_SALES',      false),
        ('5010', 'Cost of sales - subcontractors',          'EXPENSE',   NULL,                 false),
        ('5020', 'Cost of sales - direct labour',           'EXPENSE',   NULL,                 false),
        ('6000', 'Salaries and wages',                      'EXPENSE',   NULL,                 false),
        ('6100', 'Rent',                                    'EXPENSE',   NULL,                 false),
        ('6110', 'Utilities and internet',                  'EXPENSE',   NULL,                 false),
        ('6200', 'Travel and per diem',                     'EXPENSE',   NULL,                 false),
        ('6210', 'Motor vehicle running',                   'EXPENSE',   NULL,                 false),
        ('6300', 'Professional fees',                       'EXPENSE',   NULL,                 false),
        ('6310', 'Software subscriptions',                  'EXPENSE',   NULL,                 false),
        ('6320', 'Commissions paid',                        'EXPENSE',   'COMMISSION',         false),
        ('6400', 'Bank and M-PESA charges',                 'EXPENSE',   NULL,                 false),
        ('6500', 'Depreciation',                            'EXPENSE',   NULL,                 false),
        ('6800', 'General expenses',                        'EXPENSE',   'GENERAL_EXPENSE',    false),
        ('6900', 'Intercompany charges',                    'EXPENSE',   'IC_EXPENSE',         false),
        ('7000', 'Foreign exchange gains and losses',       'EXPENSE',   'FX_GAIN_LOSS',       false)
    ) AS v (code, name, type, system_key, is_bank)
    ON CONFLICT DO NOTHING
$$;

DO $$
DECLARE
    t record;
BEGIN
    FOR t IN SELECT id FROM tenants LOOP
        PERFORM set_config('app.current_tenant_id', t.id::text, true);
        INSERT INTO accounts (tenant_id, legal_entity_id, code, name, type, system_key)
        SELECT t.id, e.id, '6320', 'Commissions paid', 'EXPENSE', 'COMMISSION' FROM legal_entities e
        ON CONFLICT DO NOTHING;
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;

-- ---------------------------------------------------------------------------
-- Commission agents: people or firms who bring business, paid through a supplier record
-- ---------------------------------------------------------------------------
CREATE TABLE commission_agents (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id   uuid        NOT NULL REFERENCES tenants (id),
    supplier_id uuid        NOT NULL,
    notes       text,
    is_active   boolean     NOT NULL DEFAULT true,
    created_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, supplier_id) REFERENCES suppliers (tenant_id, id),
    UNIQUE (tenant_id, supplier_id),
    UNIQUE (tenant_id, id)
);

-- What an agent earns on one customer's invoices from one company.
CREATE TABLE commission_agreements (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        uuid           NOT NULL,
    legal_entity_id  uuid           NOT NULL,
    agent_id         uuid           NOT NULL,
    customer_id      uuid           NOT NULL,
    -- Only invoice lines of this business line count; null for all of them.
    business_line_id uuid,
    -- PERCENT: rate percent of the invoice before VAT. FIXED: fixed_amount per invoice,
    -- in the company's base currency.
    basis            text           NOT NULL CHECK (basis IN ('PERCENT', 'FIXED')),
    rate             numeric(7, 4)  CHECK (rate > 0 AND rate <= 100),
    fixed_amount     numeric(18, 2) CHECK (fixed_amount > 0),
    -- RECURRING: every invoice while the agreement runs. ONE_OFF: one invoice only, either
    -- the one named here (or the one made from the quotation named here), or the next one.
    term             text           NOT NULL CHECK (term IN ('RECURRING', 'ONE_OFF')),
    -- INVOICE: due once the invoice is posted. PAYMENT: due as the customer pays.
    payable_on       text           NOT NULL CHECK (payable_on IN ('INVOICE', 'PAYMENT')),
    quotation_id     uuid,
    invoice_id       uuid,
    start_date       date           NOT NULL,
    end_date         date,
    status           text           NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ENDED')),
    notes            text,
    created_by       uuid,
    created_at       timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, agent_id) REFERENCES commission_agents (tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES customers (tenant_id, id),
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    FOREIGN KEY (tenant_id, quotation_id) REFERENCES quotations (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, invoice_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, id),
    CHECK ((basis = 'PERCENT') = (rate IS NOT NULL)),
    CHECK ((basis = 'FIXED') = (fixed_amount IS NOT NULL)),
    CHECK (end_date IS NULL OR end_date >= start_date),
    CHECK (term = 'ONE_OFF' OR (quotation_id IS NULL AND invoice_id IS NULL))
);
CREATE INDEX commission_agreements_customer_idx ON commission_agreements (legal_entity_id, customer_id);

-- Commission earned on one posted invoice under one agreement, in base currency. What is
-- due is worked out from the invoice as it is paid and credited, so a credit note reduces
-- the commission and a part-payment releases part of it.
CREATE TABLE commissions (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        uuid           NOT NULL,
    legal_entity_id  uuid           NOT NULL,
    agreement_id     uuid           NOT NULL,
    agent_id         uuid           NOT NULL,
    invoice_id       uuid           NOT NULL,
    business_line_id uuid,
    -- The invoice amount before VAT that the commission is worked out on.
    base_amount      numeric(18, 2) NOT NULL CHECK (base_amount >= 0),
    amount           numeric(18, 2) NOT NULL CHECK (amount > 0),
    payable_on       text           NOT NULL CHECK (payable_on IN ('INVOICE', 'PAYMENT')),
    created_at       timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, agreement_id) REFERENCES commission_agreements (tenant_id, id),
    FOREIGN KEY (tenant_id, agent_id) REFERENCES commission_agents (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, invoice_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    UNIQUE (agreement_id, invoice_id),
    UNIQUE (tenant_id, legal_entity_id, id)
);
CREATE INDEX commissions_agent_idx ON commissions (legal_entity_id, agent_id);

-- The part of a commission put on an agent's bill. Lines on cancelled bills do not count.
CREATE TABLE commission_payouts (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    commission_id   uuid           NOT NULL,
    bill_id         uuid           NOT NULL,
    amount          numeric(18, 2) NOT NULL CHECK (amount > 0),
    FOREIGN KEY (tenant_id, legal_entity_id, commission_id) REFERENCES commissions (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, bill_id) REFERENCES supplier_bills (tenant_id, legal_entity_id, id),
    UNIQUE (commission_id, bill_id)
);
CREATE INDEX commission_payouts_bill_idx ON commission_payouts (bill_id);

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['commission_agents', 'commission_agreements', 'commissions', 'commission_payouts'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE ON commission_agents, commission_agreements TO erp_app;
-- Earned commissions and payouts are records: they are reduced by credit notes and
-- released again by cancelling the bill, never edited.
GRANT SELECT, INSERT ON commissions, commission_payouts TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['commissions.read', 'commissions.manage']);
