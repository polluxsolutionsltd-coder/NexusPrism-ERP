-- Phase 3b: Kenya payroll.
--
-- Each employee's pay terms (salary or hourly rate, bank or M-PESA details, recurring
-- allowances and deductions) sit in tables of their own that only payroll access reads.
--
-- A payroll run covers one company for one month. It is worked out as a draft: salaried
-- staff get their monthly salary (pro rata in the month they join or leave, less any unpaid
-- leave), hourly staff get their approved timesheet hours, and both get their recurring
-- items plus any one-off lines added to the draft (overtime, a bonus, an advance recovered).
-- Statutory deductions follow the rates in force on the last day of the month:
--
--   NSSF      6% employee and 6% employer, tier I up to the lower earnings limit and
--             tier II up to the upper limit (NSSF Act 2013 phasing).
--   SHIF      2.75% of gross pay, at least KES 300 (Social Health Insurance Act 2023).
--   Housing   1.5% employee and 1.5% employer (Affordable Housing Act 2024).
--   PAYE      graduated bands on taxable pay, less personal relief. NSSF, SHIF and the
--             housing levy are deducted before tax (Tax Laws (Amendment) Act 2024).
--   NITA      KES 50 per employee a month, paid by the employer.
--
-- The rates are data, kept per tenant with the date they took effect, so a change in the law
-- is a new row rather than a code change.
--
-- Approving a run posts it to the ledger: salaries and employer contributions as expenses,
-- each deduction to its payable account, and net pay to net salaries payable, which is
-- cleared when the salaries are paid from the bank.

-- ---------------------------------------------------------------------------
-- Statutory rates
-- ---------------------------------------------------------------------------
CREATE TABLE payroll_rates (
    tenant_id        uuid           NOT NULL REFERENCES tenants (id),
    effective_from   date           NOT NULL,
    -- PAYE bands as [{"upTo": 24000, "rate": 10}, ..., {"upTo": null, "rate": 35}], monthly.
    paye_bands       jsonb          NOT NULL,
    personal_relief  numeric(18, 2) NOT NULL CHECK (personal_relief >= 0),
    nssf_rate        numeric(6, 3)  NOT NULL CHECK (nssf_rate >= 0),
    nssf_lower_limit numeric(18, 2) NOT NULL CHECK (nssf_lower_limit >= 0),
    nssf_upper_limit numeric(18, 2) NOT NULL CHECK (nssf_upper_limit >= nssf_lower_limit),
    shif_rate        numeric(6, 3)  NOT NULL CHECK (shif_rate >= 0),
    shif_minimum     numeric(18, 2) NOT NULL CHECK (shif_minimum >= 0),
    housing_rate     numeric(6, 3)  NOT NULL CHECK (housing_rate >= 0),
    nita_per_head    numeric(18, 2) NOT NULL CHECK (nita_per_head >= 0),
    notes            text,
    PRIMARY KEY (tenant_id, effective_from)
);

CREATE FUNCTION seed_payroll_rates(p_tenant uuid) RETURNS void
    LANGUAGE sql
AS $$
    INSERT INTO payroll_rates (tenant_id, effective_from, paye_bands, personal_relief, nssf_rate, nssf_lower_limit,
                               nssf_upper_limit, shif_rate, shif_minimum, housing_rate, nita_per_head, notes)
    VALUES (p_tenant, DATE '2025-02-01',
            '[{"upTo": 24000, "rate": 10}, {"upTo": 32333, "rate": 25}, {"upTo": 500000, "rate": 30},
              {"upTo": 800000, "rate": 32.5}, {"upTo": null, "rate": 35}]',
            2400, 6, 8000, 72000, 2.75, 300, 1.5, 50, 'NSSF year 3 limits'),
           (p_tenant, DATE '2026-02-01',
            '[{"upTo": 24000, "rate": 10}, {"upTo": 32333, "rate": 25}, {"upTo": 500000, "rate": 30},
              {"upTo": 800000, "rate": 32.5}, {"upTo": null, "rate": 35}]',
            2400, 6, 9000, 108000, 2.75, 300, 1.5, 50, 'NSSF year 4 limits')
    ON CONFLICT DO NOTHING
$$;
REVOKE ALL ON FUNCTION seed_payroll_rates(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION seed_payroll_rates(uuid) TO erp_app;

-- ---------------------------------------------------------------------------
-- Pay terms
-- ---------------------------------------------------------------------------
CREATE TABLE staff_pay (
    staff_id        uuid PRIMARY KEY,
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    -- MONTHLY staff are paid a salary; HOURLY staff are paid their approved timesheet hours.
    pay_basis       text           NOT NULL DEFAULT 'MONTHLY' CHECK (pay_basis IN ('MONTHLY', 'HOURLY')),
    basic_salary    numeric(18, 2) CHECK (basic_salary >= 0),
    hourly_rate     numeric(18, 2) CHECK (hourly_rate >= 0),
    payment_method  text           NOT NULL DEFAULT 'BANK' CHECK (payment_method IN ('BANK', 'MPESA', 'CASH')),
    bank_name       text,
    bank_branch     text,
    bank_account    text,
    mpesa_phone     text,
    -- Left off payroll runs, e.g. while on unpaid leave of absence.
    on_payroll      boolean        NOT NULL DEFAULT true,
    updated_at      timestamptz    NOT NULL DEFAULT now(),
    CHECK (pay_basis <> 'MONTHLY' OR basic_salary IS NOT NULL),
    CHECK (pay_basis <> 'HOURLY' OR hourly_rate IS NOT NULL),
    FOREIGN KEY (tenant_id, legal_entity_id, staff_id) REFERENCES staff (tenant_id, legal_entity_id, id)
);

-- Allowances and deductions that recur every month, from one month to another.
CREATE TABLE staff_pay_items (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    staff_id        uuid           NOT NULL,
    kind            text           NOT NULL CHECK (kind IN ('EARNING', 'DEDUCTION')),
    name            text           NOT NULL CHECK (length(trim(name)) > 0),
    amount          numeric(18, 2) NOT NULL CHECK (amount > 0),
    -- Earnings only: taxable allowances (house, commuter) count towards PAYE and the levies;
    -- non-taxable ones (reimbursements, per diem within the limit) do not.
    taxable         boolean        NOT NULL DEFAULT true,
    from_month      date           NOT NULL CHECK (extract(day FROM from_month) = 1),
    to_month        date           CHECK (to_month IS NULL OR extract(day FROM to_month) = 1),
    CHECK (to_month IS NULL OR to_month >= from_month),
    FOREIGN KEY (tenant_id, legal_entity_id, staff_id) REFERENCES staff (tenant_id, legal_entity_id, id)
);
CREATE INDEX staff_pay_items_staff_idx ON staff_pay_items (staff_id);

-- ---------------------------------------------------------------------------
-- Runs and payslips
-- ---------------------------------------------------------------------------
CREATE TABLE payroll_runs (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         uuid        NOT NULL,
    legal_entity_id   uuid        NOT NULL,
    number            text        NOT NULL,
    -- The first day of the month paid.
    period            date        NOT NULL CHECK (extract(day FROM period) = 1),
    pay_date          date        NOT NULL,
    status            text        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'APPROVED', 'PAID')),
    notes             text,
    journal_entry_id  uuid,
    payment_entry_id  uuid,
    paid_on           date,
    created_by        uuid,
    created_at        timestamptz NOT NULL DEFAULT now(),
    approved_by       uuid,
    approved_at       timestamptz,
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    -- One run a month per company.
    UNIQUE (tenant_id, legal_entity_id, period),
    UNIQUE (tenant_id, id)
);

CREATE TABLE payslips (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         uuid           NOT NULL,
    run_id            uuid           NOT NULL,
    staff_id          uuid           NOT NULL,
    pay_basis         text           NOT NULL,
    hours             numeric(10, 2),
    unpaid_days       numeric(6, 1)  NOT NULL DEFAULT 0,
    gross_pay         numeric(18, 2) NOT NULL DEFAULT 0,
    taxable_gross     numeric(18, 2) NOT NULL DEFAULT 0,
    nssf_tier1        numeric(18, 2) NOT NULL DEFAULT 0,
    nssf_tier2        numeric(18, 2) NOT NULL DEFAULT 0,
    shif              numeric(18, 2) NOT NULL DEFAULT 0,
    housing_levy      numeric(18, 2) NOT NULL DEFAULT 0,
    taxable_pay       numeric(18, 2) NOT NULL DEFAULT 0,
    tax_charged       numeric(18, 2) NOT NULL DEFAULT 0,
    personal_relief   numeric(18, 2) NOT NULL DEFAULT 0,
    paye              numeric(18, 2) NOT NULL DEFAULT 0,
    other_deductions  numeric(18, 2) NOT NULL DEFAULT 0,
    net_pay           numeric(18, 2) NOT NULL DEFAULT 0,
    employer_nssf     numeric(18, 2) NOT NULL DEFAULT 0,
    employer_housing  numeric(18, 2) NOT NULL DEFAULT 0,
    nita              numeric(18, 2) NOT NULL DEFAULT 0,
    -- How and where it is paid, as at the run.
    payment_method    text           NOT NULL,
    pay_to            text,
    FOREIGN KEY (tenant_id, run_id) REFERENCES payroll_runs (tenant_id, id) ON DELETE CASCADE,
    UNIQUE (run_id, staff_id),
    UNIQUE (tenant_id, id)
);
CREATE INDEX payslips_staff_idx ON payslips (staff_id);

CREATE TABLE payslip_lines (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id   uuid           NOT NULL,
    payslip_id  uuid           NOT NULL,
    kind        text           NOT NULL CHECK (kind IN ('EARNING', 'DEDUCTION')),
    name        text           NOT NULL CHECK (length(trim(name)) > 0),
    amount      numeric(18, 2) NOT NULL CHECK (amount > 0),
    taxable     boolean        NOT NULL DEFAULT true,
    -- BASIC, HOURS, UNPAID_LEAVE, RECURRING or ONE_OFF. Only one-off lines are edited by hand.
    source      text           NOT NULL CHECK (source IN ('BASIC', 'HOURS', 'UNPAID_LEAVE', 'RECURRING', 'ONE_OFF')),
    FOREIGN KEY (tenant_id, payslip_id) REFERENCES payslips (tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX payslip_lines_payslip_idx ON payslip_lines (payslip_id);

-- An approved run is the record of what was paid and filed: it cannot change.
CREATE FUNCTION payroll_run_frozen() RETURNS trigger
    LANGUAGE plpgsql
AS $$
DECLARE
    v_status text;
BEGIN
    IF TG_TABLE_NAME = 'payroll_runs' THEN
        IF OLD.status <> 'DRAFT' AND (TG_OP = 'DELETE'
                OR NEW.period <> OLD.period OR NEW.pay_date <> OLD.pay_date OR NEW.number <> OLD.number
                OR (OLD.status = 'PAID' AND NEW.status <> 'PAID') OR (NEW.status = 'DRAFT')) THEN
            RAISE EXCEPTION 'Payroll run % is % and cannot be changed', OLD.number, lower(OLD.status);
        END IF;
    ELSE
        IF TG_TABLE_NAME = 'payslips' THEN
            SELECT r.status INTO v_status FROM payroll_runs r
             WHERE r.id = (CASE WHEN TG_OP = 'DELETE' THEN OLD.run_id ELSE NEW.run_id END);
        ELSE
            SELECT r.status INTO v_status FROM payroll_runs r JOIN payslips p ON p.run_id = r.id
             WHERE p.id = (CASE WHEN TG_OP = 'DELETE' THEN OLD.payslip_id ELSE NEW.payslip_id END);
        END IF;
        IF v_status IS NOT NULL AND v_status <> 'DRAFT' THEN
            RAISE EXCEPTION 'This payroll run is % and cannot be changed', lower(v_status);
        END IF;
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER payroll_runs_frozen BEFORE UPDATE OR DELETE ON payroll_runs
    FOR EACH ROW EXECUTE FUNCTION payroll_run_frozen();
CREATE TRIGGER payslips_frozen BEFORE INSERT OR UPDATE OR DELETE ON payslips
    FOR EACH ROW EXECUTE FUNCTION payroll_run_frozen();
CREATE TRIGGER payslip_lines_frozen BEFORE INSERT OR UPDATE OR DELETE ON payslip_lines
    FOR EACH ROW EXECUTE FUNCTION payroll_run_frozen();

-- ---------------------------------------------------------------------------
-- Accounts: payroll postings use these system accounts.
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

-- Existing companies: mark their payroll accounts and add the new ones. An account whose code
-- is taken by something else is left alone and the key goes on a fresh account instead.
DO $$
DECLARE
    t record;
    v record;
BEGIN
    FOR t IN SELECT id FROM tenants LOOP
        PERFORM set_config('app.current_tenant_id', t.id::text, true);
        FOR v IN SELECT * FROM (VALUES
                ('2200', 'PAYE payable', 'LIABILITY', 'PAYE_PAYABLE'),
                ('2210', 'NSSF payable', 'LIABILITY', 'NSSF_PAYABLE'),
                ('2220', 'SHIF payable', 'LIABILITY', 'SHIF_PAYABLE'),
                ('2230', 'Housing levy payable', 'LIABILITY', 'HOUSING_LEVY_PAYABLE'),
                ('2240', 'NITA levy payable', 'LIABILITY', 'NITA_PAYABLE'),
                ('2250', 'Net salaries payable', 'LIABILITY', 'NET_PAY_PAYABLE'),
                ('2260', 'Other payroll deductions payable', 'LIABILITY', 'PAYROLL_DEDUCTIONS'),
                ('6000', 'Salaries and wages', 'EXPENSE', 'SALARIES'),
                ('6010', 'Employer statutory contributions', 'EXPENSE', 'EMPLOYER_CONTRIBUTIONS'))
                AS x (code, name, type, key) LOOP
            UPDATE accounts SET system_key = v.key
             WHERE tenant_id = t.id AND code = v.code AND type = v.type AND system_key IS NULL
               AND NOT EXISTS (SELECT 1 FROM accounts a WHERE a.legal_entity_id = accounts.legal_entity_id
                                                         AND a.system_key = v.key);
            INSERT INTO accounts (tenant_id, legal_entity_id, code, name, type, system_key)
            SELECT t.id, e.id, v.code, v.name, v.type, v.key FROM legal_entities e
            WHERE NOT EXISTS (SELECT 1 FROM accounts a WHERE a.legal_entity_id = e.id AND a.system_key = v.key)
            ON CONFLICT DO NOTHING;
        END LOOP;
        PERFORM seed_payroll_rates(t.id);
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;

-- ---------------------------------------------------------------------------
-- Row-level security, grants and permissions
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['payroll_rates', 'staff_pay', 'staff_pay_items', 'payroll_runs', 'payslips',
                             'payslip_lines'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE ON payroll_rates, staff_pay TO erp_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON staff_pay_items, payroll_runs, payslips, payslip_lines TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['payroll.read', 'payroll.manage', 'payroll.approve']);
