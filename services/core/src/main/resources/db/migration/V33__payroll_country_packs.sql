-- Country packs, part 2: payroll outside Kenya.
--
-- Kenya keeps its own calculation and rates (payroll_rates). Other countries use a general
-- engine: monthly income tax bands, an optional personal relief, and a list of social
-- security contributions and payroll levies, each with an employee and an employer rate.
-- The rates are kept per tenant and per country, take effect from a date, and can be
-- corrected under Payroll > Statutory rates when the law changes.

-- ---------------------------------------------------------------------------
-- Rates
-- ---------------------------------------------------------------------------
CREATE TABLE payroll_country_rates (
    tenant_id       uuid           NOT NULL REFERENCES tenants (id),
    country_code    char(2)        NOT NULL CHECK (country_code ~ '^[A-Z]{2}$'),
    effective_from  date           NOT NULL,
    -- Monthly income tax bands, as for Kenya: [{"upTo": 235000, "rate": 0}, ..., {"upTo": null, "rate": 40}].
    paye_bands      jsonb          NOT NULL,
    personal_relief numeric(18, 2) NOT NULL DEFAULT 0 CHECK (personal_relief >= 0),
    -- [{"code": "NSSF", "label": "NSSF", "employeeRate": 5, "employerRate": 10, "base": "GROSS",
    --   "deductible": false, "cap": null, "minEmployees": null}]
    -- base: GROSS (all earnings), TAXABLE (taxable earnings) or NET (pay after tax and the other
    -- contributions). deductible: the employee's part is taken off pay before income tax.
    -- cap: the most pay the rate applies to. minEmployees: only for employers with at least this many.
    contributions   jsonb          NOT NULL DEFAULT '[]',
    notes           text,
    PRIMARY KEY (tenant_id, country_code, effective_from)
);

ALTER TABLE payroll_country_rates ENABLE ROW LEVEL SECURITY;
ALTER TABLE payroll_country_rates FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON payroll_country_rates USING (tenant_id = app_current_tenant())
    WITH CHECK (tenant_id = app_current_tenant());
GRANT SELECT, INSERT, UPDATE ON payroll_country_rates TO erp_app;

-- Rates as published in late 2026. Check them with a local adviser before the first run.
CREATE FUNCTION seed_country_payroll_rates(p_tenant uuid) RETURNS void
    LANGUAGE sql
AS $$
    INSERT INTO payroll_country_rates (tenant_id, country_code, effective_from, paye_bands, personal_relief,
                                       contributions, notes)
    VALUES
        (p_tenant, 'UG', DATE '2025-07-01',
         '[{"upTo": 335000, "rate": 0}, {"upTo": 410000, "rate": 20}, {"upTo": 485000, "rate": 25},
           {"upTo": 10000000, "rate": 30}, {"upTo": null, "rate": 40}]',
         0,
         '[{"code": "NSSF", "label": "NSSF", "employeeRate": 5, "employerRate": 10, "base": "GROSS",
            "deductible": false, "cap": null, "minEmployees": null}]',
         'URA resident bands (30% plus the 10% surcharge above UGX 10m). Local service tax is not included.'),
        (p_tenant, 'TZ', DATE '2025-07-01',
         '[{"upTo": 270000, "rate": 0}, {"upTo": 520000, "rate": 8}, {"upTo": 760000, "rate": 20},
           {"upTo": 1000000, "rate": 25}, {"upTo": null, "rate": 30}]',
         0,
         '[{"code": "NSSF", "label": "NSSF", "employeeRate": 10, "employerRate": 10, "base": "GROSS",
            "deductible": true, "cap": null, "minEmployees": null},
           {"code": "SDL", "label": "Skills and development levy", "employeeRate": 0, "employerRate": 3.5,
            "base": "GROSS", "deductible": false, "cap": null, "minEmployees": 10},
           {"code": "WCF", "label": "Workers compensation fund", "employeeRate": 0, "employerRate": 0.5,
            "base": "GROSS", "deductible": false, "cap": null, "minEmployees": null}]',
         'Mainland resident bands. NSSF for the private sector; public bodies use PSSSF.'),
        (p_tenant, 'RW', DATE '2026-01-01',
         '[{"upTo": 60000, "rate": 0}, {"upTo": 100000, "rate": 10}, {"upTo": 200000, "rate": 20},
           {"upTo": null, "rate": 30}]',
         0,
         '[{"code": "PENSION", "label": "RSSB pension", "employeeRate": 6, "employerRate": 6, "base": "GROSS",
            "deductible": false, "cap": null, "minEmployees": null},
           {"code": "MATERNITY", "label": "RSSB maternity leave", "employeeRate": 0.3, "employerRate": 0.3,
            "base": "GROSS", "deductible": false, "cap": null, "minEmployees": null},
           {"code": "HAZARDS", "label": "RSSB occupational hazards", "employeeRate": 0, "employerRate": 2,
            "base": "GROSS", "deductible": false, "cap": null, "minEmployees": null},
           {"code": "CBHI", "label": "CBHI (community health)", "employeeRate": 0.5, "employerRate": 0,
            "base": "NET", "deductible": false, "cap": null, "minEmployees": null}]',
         'Pension is 12% in 2026 and rises by 2 points a year to 20% in 2030: add a new row each January.'),
        (p_tenant, 'ET', DATE '2025-07-07',
         '[{"upTo": 2000, "rate": 0}, {"upTo": 4000, "rate": 15}, {"upTo": 7000, "rate": 20},
           {"upTo": 10000, "rate": 25}, {"upTo": 14000, "rate": 30}, {"upTo": null, "rate": 35}]',
         0,
         '[{"code": "PENSION", "label": "Private pension", "employeeRate": 7, "employerRate": 11,
            "base": "TAXABLE", "deductible": false, "cap": null, "minEmployees": null}]',
         'Income Tax Proclamation 979/2016 as amended in 2025. Pension is on basic salary: mark allowances not taxable or use one-off lines.')
    ON CONFLICT DO NOTHING
$$;
REVOKE ALL ON FUNCTION seed_country_payroll_rates(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION seed_country_payroll_rates(uuid) TO erp_app;

-- ---------------------------------------------------------------------------
-- Payslips: the country, and the contributions worked out by the general engine
-- ---------------------------------------------------------------------------
ALTER TABLE payslips
    ADD COLUMN country_code       char(2)        NOT NULL DEFAULT 'KE',
    -- [{"code": "NSSF", "label": "NSSF", "base": 1000000, "employee": 50000, "employer": 100000}]
    ADD COLUMN statutory          jsonb          NOT NULL DEFAULT '[]',
    ADD COLUMN statutory_employee numeric(18, 2) NOT NULL DEFAULT 0,
    ADD COLUMN statutory_employer numeric(18, 2) NOT NULL DEFAULT 0;

-- ---------------------------------------------------------------------------
-- An account for social security and levies outside Kenya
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
        ('2270', 'Social security and payroll levies payable', 'LIABILITY', 'STATUTORY_PAYABLE', false),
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
        PERFORM seed_country_payroll_rates(t.id);
        INSERT INTO accounts (tenant_id, legal_entity_id, code, name, type, system_key)
        SELECT t.id, e.id, '2270', 'Social security and payroll levies payable', 'LIABILITY', 'STATUTORY_PAYABLE'
        FROM legal_entities e
        WHERE NOT EXISTS (SELECT 1 FROM accounts a WHERE a.legal_entity_id = e.id AND a.system_key = 'STATUTORY_PAYABLE')
        ON CONFLICT DO NOTHING;
        INSERT INTO accounts (tenant_id, legal_entity_id, code, name, type, system_key)
        SELECT t.id, e.id, '2271', 'Social security and payroll levies payable', 'LIABILITY', 'STATUTORY_PAYABLE'
        FROM legal_entities e
        WHERE NOT EXISTS (SELECT 1 FROM accounts a WHERE a.legal_entity_id = e.id AND a.system_key = 'STATUTORY_PAYABLE')
        ON CONFLICT DO NOTHING;
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;

-- ---------------------------------------------------------------------------
-- Staff outside Kenya have a local tax number, not a KRA PIN: the format is now checked by
-- the application for Kenyan companies only.
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    c record;
BEGIN
    FOR c IN SELECT conname FROM pg_constraint
             WHERE conrelid = 'staff'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%kra_pin%'
    LOOP
        EXECUTE format('ALTER TABLE staff DROP CONSTRAINT %I', c.conname);
    END LOOP;
END
$$;
ALTER TABLE staff ADD CONSTRAINT staff_tax_number_length CHECK (kra_pin IS NULL OR length(kra_pin) <= 30);
