-- Phase 5, part 3: IFRS 15 revenue deferral and allocation.
--
-- Revenue is recognised when the customer gets what was promised, not when it is invoiced:
--   * An invoice line can carry a service period. Its income goes to deferred revenue (a
--     contract liability) and is recognised month by month over the period, by days.
--   * A revenue arrangement bundles several performance obligations sold for one price (for
--     example a weighbridge, its installation and a year of support). The price is allocated
--     to each obligation in proportion to its standalone selling price. Invoices for the
--     arrangement go to deferred revenue; each obligation is recognised over its period or on
--     the date it is satisfied, whatever has been invoiced. Recognised but not yet invoiced
--     shows as a contract asset.
-- A recognition run posts what is due, up to a date, as journals from deferred revenue to income.

-- ---------------------------------------------------------------------------
-- Deferred revenue account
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
        ('2200', 'PAYE payable',                            'LIABILITY', 'PAYE_PAYABLE',       false),
        ('2210', 'NSSF payable',                            'LIABILITY', 'NSSF_PAYABLE',       false),
        ('2220', 'SHIF payable',                            'LIABILITY', 'SHIF_PAYABLE',       false),
        ('2230', 'Housing levy payable',                    'LIABILITY', 'HOUSING_LEVY_PAYABLE', false),
        ('2240', 'NITA levy payable',                       'LIABILITY', 'NITA_PAYABLE',       false),
        ('2250', 'Net salaries payable',                    'LIABILITY', 'NET_PAY_PAYABLE',    false),
        ('2260', 'Other payroll deductions payable',        'LIABILITY', 'PAYROLL_DEDUCTIONS', false),
        ('2300', 'Accrued expenses',                        'LIABILITY', NULL,                 false),
        ('2310', 'Goods received not invoiced',             'LIABILITY', 'GRNI',               false),
        ('2400', 'Customer deposits',                       'LIABILITY', NULL,                 false),
        ('2410', 'Deferred revenue (contract liabilities)', 'LIABILITY', 'DEFERRED_REVENUE',   false),
        ('3000', 'Share capital',                           'EQUITY',    NULL,                 false),
        ('3100', 'Retained earnings',                       'EQUITY',    'RETAINED_EARNINGS',  false),
        ('4000', 'Sales',                                   'INCOME',    'SALES',              false),
        ('4100', 'Support and maintenance income',          'INCOME',    NULL,                 false),
        ('4800', 'Other income',                            'INCOME',    NULL,                 false),
        ('4900', 'Intercompany revenue',                    'INCOME',    'IC_REVENUE',         false),
        ('5000', 'Cost of sales - materials',               'EXPENSE',   'COST_OF_SALES',      false),
        ('5010', 'Cost of sales - subcontractors',          'EXPENSE',   NULL,                 false),
        ('5020', 'Cost of sales - direct labour',           'EXPENSE',   NULL,                 false),
        ('5030', 'Stock adjustments and write-offs',        'EXPENSE',   'STOCK_ADJUSTMENT',   false),
        ('6000', 'Salaries and wages',                      'EXPENSE',   'SALARIES',           false),
        ('6010', 'Employer statutory contributions',        'EXPENSE',   'EMPLOYER_CONTRIBUTIONS', false),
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
        UPDATE accounts SET system_key = 'DEFERRED_REVENUE'
         WHERE tenant_id = t.id AND code = '2410' AND type = 'LIABILITY' AND system_key IS NULL
           AND NOT EXISTS (SELECT 1 FROM accounts a WHERE a.legal_entity_id = accounts.legal_entity_id
                                                     AND a.system_key = 'DEFERRED_REVENUE');
        INSERT INTO accounts (tenant_id, legal_entity_id, code, name, type, system_key)
        SELECT t.id, e.id, '2410', 'Deferred revenue (contract liabilities)', 'LIABILITY', 'DEFERRED_REVENUE'
        FROM legal_entities e
        WHERE NOT EXISTS (SELECT 1 FROM accounts a WHERE a.legal_entity_id = e.id AND a.system_key = 'DEFERRED_REVENUE')
        ON CONFLICT DO NOTHING;
        -- Code 2410 taken by another account: use the next free code.
        INSERT INTO accounts (tenant_id, legal_entity_id, code, name, type, system_key)
        SELECT t.id, e.id, '2411', 'Deferred revenue (contract liabilities)', 'LIABILITY', 'DEFERRED_REVENUE'
        FROM legal_entities e
        WHERE NOT EXISTS (SELECT 1 FROM accounts a WHERE a.legal_entity_id = e.id AND a.system_key = 'DEFERRED_REVENUE')
        ON CONFLICT DO NOTHING;
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;

-- ---------------------------------------------------------------------------
-- Service periods on invoice lines
-- ---------------------------------------------------------------------------
ALTER TABLE sales_invoice_lines ADD COLUMN service_from date;
ALTER TABLE sales_invoice_lines ADD COLUMN service_to date;
ALTER TABLE sales_invoice_lines ADD CONSTRAINT sales_invoice_lines_service_check
    CHECK ((service_from IS NULL) = (service_to IS NULL) AND (service_to IS NULL OR service_to >= service_from));

-- ---------------------------------------------------------------------------
-- Revenue arrangements and performance obligations
-- ---------------------------------------------------------------------------
CREATE TABLE revenue_arrangements (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         uuid           NOT NULL,
    legal_entity_id   uuid           NOT NULL,
    number            text           NOT NULL,
    customer_id       uuid           NOT NULL,
    title             text           NOT NULL CHECK (length(trim(title)) > 0),
    -- The total the customer pays for everything in it, before VAT, in the base currency.
    transaction_price numeric(18, 2) NOT NULL CHECK (transaction_price >= 0),
    contract_date     date           NOT NULL,
    status            text           NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'ACTIVE', 'CANCELLED')),
    notes             text,
    activated_at      timestamptz,
    activated_by      uuid,
    created_by        uuid,
    created_at        timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES customers (tenant_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id)
);

CREATE TABLE performance_obligations (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         uuid           NOT NULL,
    legal_entity_id   uuid           NOT NULL,
    arrangement_id    uuid           NOT NULL,
    line_no           smallint       NOT NULL,
    description       text           NOT NULL CHECK (length(trim(description)) > 0),
    -- What it would sell for on its own; the price is shared out in proportion.
    standalone_price  numeric(18, 2) NOT NULL CHECK (standalone_price >= 0),
    allocated_price   numeric(18, 2),
    pattern           text           NOT NULL CHECK (pattern IN ('OVER_TIME', 'POINT_IN_TIME')),
    start_date        date,
    end_date          date,
    satisfied_on      date,
    income_account_id uuid,
    business_line_id  uuid,
    FOREIGN KEY (tenant_id, legal_entity_id, arrangement_id)
        REFERENCES revenue_arrangements (tenant_id, legal_entity_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, legal_entity_id, income_account_id) REFERENCES accounts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    UNIQUE (arrangement_id, line_no),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK (pattern <> 'OVER_TIME' OR (start_date IS NOT NULL AND end_date IS NOT NULL AND end_date >= start_date)),
    CHECK (pattern <> 'POINT_IN_TIME' OR (start_date IS NULL AND end_date IS NULL))
);

ALTER TABLE sales_invoices ADD COLUMN revenue_arrangement_id uuid;
ALTER TABLE sales_invoices ADD CONSTRAINT sales_invoices_arrangement_fk
    FOREIGN KEY (tenant_id, legal_entity_id, revenue_arrangement_id)
    REFERENCES revenue_arrangements (tenant_id, legal_entity_id, id);
CREATE INDEX sales_invoices_arrangement_idx ON sales_invoices (revenue_arrangement_id)
    WHERE revenue_arrangement_id IS NOT NULL;

-- ---------------------------------------------------------------------------
-- Recognition schedules
-- ---------------------------------------------------------------------------
CREATE TABLE revenue_schedules (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         uuid           NOT NULL,
    legal_entity_id   uuid           NOT NULL,
    source            text           NOT NULL CHECK (source IN ('INVOICE_LINE', 'OBLIGATION')),
    invoice_id        uuid,
    invoice_line_no   smallint,
    obligation_id     uuid,
    customer_id       uuid           NOT NULL,
    description       text           NOT NULL,
    income_account_id uuid           NOT NULL,
    business_line_id  uuid,
    -- In the base currency; negative for a credit note.
    amount            numeric(18, 2) NOT NULL,
    start_date        date           NOT NULL,
    end_date          date           NOT NULL,
    created_at        timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, invoice_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, obligation_id) REFERENCES performance_obligations (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, income_account_id) REFERENCES accounts (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, id),
    UNIQUE (invoice_id, invoice_line_no),
    UNIQUE (obligation_id),
    CHECK ((source = 'INVOICE_LINE') = (invoice_id IS NOT NULL AND invoice_line_no IS NOT NULL)),
    CHECK ((source = 'OBLIGATION') = (obligation_id IS NOT NULL)),
    CHECK (end_date >= start_date)
);

CREATE TABLE revenue_schedule_lines (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id        uuid           NOT NULL,
    legal_entity_id  uuid           NOT NULL,
    schedule_id      uuid           NOT NULL,
    -- The last day of the slice: a month end, or the period's or obligation's own end.
    recognize_on     date           NOT NULL,
    amount           numeric(18, 2) NOT NULL,
    journal_entry_id uuid,
    posted_on        date,
    FOREIGN KEY (tenant_id, legal_entity_id, schedule_id) REFERENCES revenue_schedules (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, journal_entry_id) REFERENCES journal_entries (tenant_id, legal_entity_id, id),
    -- Posted with no journal when a month's slices net to nothing on every account.
    CHECK (journal_entry_id IS NULL OR posted_on IS NOT NULL)
);
CREATE INDEX revenue_schedule_lines_due_idx ON revenue_schedule_lines (legal_entity_id, recognize_on)
    WHERE posted_on IS NULL;
CREATE INDEX revenue_schedule_lines_schedule_idx ON revenue_schedule_lines (schedule_id, recognize_on);

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['revenue_arrangements', 'performance_obligations', 'revenue_schedules',
                             'revenue_schedule_lines'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE ON revenue_arrangements TO erp_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON revenue_schedules, revenue_schedule_lines TO erp_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON performance_obligations TO erp_app;
