-- Phase 1a: accounting core.
--
-- Each legal entity keeps its own books: its own chart of accounts, journal numbering and
-- lock date. Journals are append-only for the app role (corrections are reversals), and
-- the database itself refuses an unbalanced entry or one dated inside a locked period.

-- ---------------------------------------------------------------------------
-- Business lines: a configurable reporting dimension on every journal line
-- (cabling, data centre, weighing, software, support, ...). Shared by the group.
-- ---------------------------------------------------------------------------
CREATE TABLE business_lines (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id  uuid        NOT NULL REFERENCES tenants (id),
    code       text        NOT NULL CHECK (code ~ '^[A-Z0-9_]{2,20}$'),
    name       text        NOT NULL,
    is_active  boolean     NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id)
);

-- Journals dated on or before this date are refused for the entity.
ALTER TABLE legal_entities ADD COLUMN books_locked_until date;

-- ---------------------------------------------------------------------------
-- Chart of accounts, one per legal entity.
-- system_key marks the accounts that automatic postings use (AR, AP, VAT, ...).
-- ---------------------------------------------------------------------------
CREATE TABLE accounts (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    code            text        NOT NULL CHECK (code ~ '^[0-9A-Z-]{1,20}$'),
    name            text        NOT NULL,
    type            text        NOT NULL CHECK (type IN ('ASSET', 'LIABILITY', 'EQUITY', 'INCOME', 'EXPENSE')),
    system_key      text CHECK (system_key ~ '^[A-Z_]{2,40}$'),
    is_bank         boolean     NOT NULL DEFAULT false,
    is_active       boolean     NOT NULL DEFAULT true,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    UNIQUE (tenant_id, legal_entity_id, code),
    UNIQUE (tenant_id, legal_entity_id, system_key),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK (NOT is_bank OR type = 'ASSET')
);

-- ---------------------------------------------------------------------------
-- Gapless document numbers per entity and document type (JE, INV, PO, ...).
-- ---------------------------------------------------------------------------
CREATE TABLE document_sequences (
    tenant_id       uuid   NOT NULL,
    legal_entity_id uuid   NOT NULL,
    doc_type        text   NOT NULL,
    next_value      bigint NOT NULL DEFAULT 1,
    PRIMARY KEY (tenant_id, legal_entity_id, doc_type),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id)
);

-- ---------------------------------------------------------------------------
-- Journal entries and lines. Amounts are in the entity's base currency.
-- ---------------------------------------------------------------------------
CREATE TABLE journal_entries (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    number          text        NOT NULL,
    entry_date      date        NOT NULL,
    memo            text        NOT NULL,
    source_type     text        NOT NULL CHECK (source_type ~ '^[A-Z_]{2,40}$'),
    source_id       uuid,
    reversal_of     uuid,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, reversal_of) REFERENCES journal_entries (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id)
);
CREATE INDEX journal_entries_date_idx ON journal_entries (tenant_id, legal_entity_id, entry_date);
CREATE INDEX journal_entries_source_idx ON journal_entries (tenant_id, source_type, source_id);
-- An entry can be reversed at most once.
CREATE UNIQUE INDEX journal_entries_one_reversal ON journal_entries (reversal_of) WHERE reversal_of IS NOT NULL;

CREATE TABLE journal_lines (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id        uuid          NOT NULL,
    legal_entity_id  uuid          NOT NULL,
    entry_id         uuid          NOT NULL,
    line_no          smallint      NOT NULL,
    account_id       uuid          NOT NULL,
    business_line_id uuid,
    description      text,
    debit            numeric(18, 2) NOT NULL DEFAULT 0 CHECK (debit >= 0),
    credit           numeric(18, 2) NOT NULL DEFAULT 0 CHECK (credit >= 0),
    CHECK ((debit = 0) <> (credit = 0)),
    FOREIGN KEY (tenant_id, legal_entity_id, entry_id) REFERENCES journal_entries (tenant_id, legal_entity_id, id),
    -- The account must belong to the same entity as the entry.
    FOREIGN KEY (tenant_id, legal_entity_id, account_id) REFERENCES accounts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    UNIQUE (entry_id, line_no)
);
CREATE INDEX journal_lines_account_idx ON journal_lines (tenant_id, legal_entity_id, account_id);

-- Refuse entries dated inside a locked period.
CREATE FUNCTION journal_entry_check_lock() RETURNS trigger
    LANGUAGE plpgsql
AS $$
DECLARE
    locked date;
BEGIN
    SELECT books_locked_until INTO locked FROM legal_entities WHERE id = NEW.legal_entity_id;
    IF locked IS NOT NULL AND NEW.entry_date <= locked THEN
        RAISE EXCEPTION 'Books are locked up to %; entry dated % refused', locked, NEW.entry_date
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER journal_entry_lock BEFORE INSERT ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION journal_entry_check_lock();

-- At commit, every new entry must have at least two lines and balance.
CREATE FUNCTION journal_entry_check_balance() RETURNS trigger
    LANGUAGE plpgsql
AS $$
DECLARE
    line_count int;
    total_debit numeric;
    total_credit numeric;
BEGIN
    SELECT count(*), coalesce(sum(debit), 0), coalesce(sum(credit), 0)
      INTO line_count, total_debit, total_credit
      FROM journal_lines WHERE entry_id = NEW.id;
    IF line_count < 2 OR total_debit <> total_credit THEN
        RAISE EXCEPTION 'Journal entry % is unbalanced or incomplete (% lines, debit %, credit %)',
            NEW.number, line_count, total_debit, total_credit
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END
$$;
CREATE CONSTRAINT TRIGGER journal_entry_balanced AFTER INSERT ON journal_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION journal_entry_check_balance();

-- ---------------------------------------------------------------------------
-- Default data. These run as the caller, so row-level security still applies:
-- they can only write rows for the tenant set on the connection.
-- ---------------------------------------------------------------------------
CREATE FUNCTION seed_default_business_lines(p_tenant uuid) RETURNS void
    LANGUAGE sql
AS $$
    INSERT INTO business_lines (tenant_id, code, name)
    VALUES (p_tenant, 'CABLING', 'Structured cabling'),
           (p_tenant, 'DATACENTRE', 'Data centre'),
           (p_tenant, 'WEIGHING', 'Weighing systems'),
           (p_tenant, 'SOFTWARE', 'Software development'),
           (p_tenant, 'SUPPORT', 'Support and maintenance'),
           (p_tenant, 'ADMIN', 'Administration')
    ON CONFLICT DO NOTHING
$$;

-- A Kenyan chart of accounts for a services and engineering company.
CREATE FUNCTION seed_default_chart(p_tenant uuid, p_entity uuid) RETURNS void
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
        ('6400', 'Bank and M-PESA charges',                 'EXPENSE',   NULL,                 false),
        ('6500', 'Depreciation',                            'EXPENSE',   NULL,                 false),
        ('6800', 'General expenses',                        'EXPENSE',   'GENERAL_EXPENSE',    false),
        ('6900', 'Intercompany charges',                    'EXPENSE',   'IC_EXPENSE',         false),
        ('7000', 'Foreign exchange gains and losses',       'EXPENSE',   'FX_GAIN_LOSS',       false)
    ) AS v (code, name, type, system_key, is_bank)
    ON CONFLICT DO NOTHING
$$;

-- Adds permissions to a built-in role in every tenant. Used by migrations, which run as
-- the schema owner; row-level security is forced, so it switches tenant for each one.
CREATE FUNCTION migration_grant_role_permissions(p_role text, p_perms text[]) RETURNS void
    LANGUAGE plpgsql
AS $$
DECLARE
    t record;
BEGIN
    FOR t IN SELECT id FROM tenants LOOP
        PERFORM set_config('app.current_tenant_id', t.id::text, true);
        UPDATE roles
           SET permissions = ARRAY(SELECT DISTINCT p FROM unnest(permissions || p_perms) AS p ORDER BY p)
         WHERE code = p_role AND is_system;
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;
REVOKE ALL ON FUNCTION migration_grant_role_permissions(text, text[]) FROM PUBLIC;

-- ---------------------------------------------------------------------------
-- Row-level security and grants.
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['business_lines', 'accounts', 'document_sequences', 'journal_entries', 'journal_lines'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE ON business_lines, accounts, document_sequences TO erp_app;
-- Posted journals are never edited or deleted by the app; mistakes are reversed.
GRANT SELECT, INSERT ON journal_entries, journal_lines TO erp_app;
GRANT EXECUTE ON FUNCTION seed_default_business_lines(uuid), seed_default_chart(uuid, uuid) TO erp_app;

-- ---------------------------------------------------------------------------
-- Existing tenants: default business lines, a chart for each company, permissions.
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    t record;
    e record;
BEGIN
    FOR t IN SELECT id FROM tenants LOOP
        PERFORM set_config('app.current_tenant_id', t.id::text, true);
        PERFORM seed_default_business_lines(t.id);
        FOR e IN SELECT id FROM legal_entities LOOP
            PERFORM seed_default_chart(t.id, e.id);
        END LOOP;
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['accounting.read', 'accounting.post', 'accounting.manage']);
SELECT migration_grant_role_permissions('VIEWER', ARRAY['accounting.read']);
