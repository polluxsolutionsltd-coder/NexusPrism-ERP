-- Phase 2a: inventory.
--
-- Items are shared by every company in the group. Each company keeps stock in its own
-- warehouses: the main store, project sites and service vans. Stock is valued at a moving
-- average cost per warehouse, and every movement is recorded in stock_moves, which is never
-- edited. Serial-tracked items (switches, scales, laptops, cargo seals) are followed one by
-- one by serial, MAC or IMEI. Cable is tracked per reel, by the length left on it.
--
-- Goods arrive on a goods received note, usually against a purchase order: inventory is
-- debited and "goods received not invoiced" credited at the order price. The supplier's
-- bill then debits that account instead of an expense, so the balance left on it is what
-- has been received but not yet billed (or billed at a different price).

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
        SELECT t.id, e.id, v.code, v.name, v.type, v.key FROM legal_entities e
        CROSS JOIN (VALUES ('2310', 'Goods received not invoiced', 'LIABILITY', 'GRNI'),
                           ('5030', 'Stock adjustments and write-offs', 'EXPENSE', 'STOCK_ADJUSTMENT'))
             AS v (code, name, type, key)
        ON CONFLICT DO NOTHING;
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;

-- ---------------------------------------------------------------------------
-- Items and warehouses
-- ---------------------------------------------------------------------------
CREATE TABLE items (
    id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id            uuid           NOT NULL REFERENCES tenants (id),
    code                 text           NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9_./-]{1,39}$'),
    name                 text           NOT NULL CHECK (length(trim(name)) > 0),
    description          text,
    -- STOCK items are counted in warehouses; SERVICE items (labour, licences) are not.
    kind                 text           NOT NULL DEFAULT 'STOCK' CHECK (kind IN ('STOCK', 'SERVICE')),
    -- How stock is followed: by quantity only, one by one by serial, or per cable reel.
    tracking             text           NOT NULL DEFAULT 'NONE' CHECK (tracking IN ('NONE', 'SERIAL', 'REEL')),
    unit                 text           NOT NULL DEFAULT 'pcs',
    category             text,
    tax_code             char(1)        NOT NULL DEFAULT 'B' CHECK (tax_code IN ('A', 'B', 'C', 'D', 'E')),
    sale_price           numeric(18, 4) CHECK (sale_price >= 0),
    -- Usual length of a full reel, for reel-tracked cable.
    reel_length          numeric(18, 3) CHECK (reel_length > 0),
    reorder_level        numeric(18, 3) CHECK (reorder_level >= 0),
    business_line_id     uuid,
    is_active            boolean        NOT NULL DEFAULT true,
    created_at           timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id),
    CHECK (kind = 'STOCK' OR tracking = 'NONE')
);

CREATE TABLE warehouses (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    code            text        NOT NULL CHECK (code ~ '^[A-Z0-9_-]{2,20}$'),
    name            text        NOT NULL CHECK (length(trim(name)) > 0),
    -- STORE: a store or warehouse. SITE: stock held at a project site. VAN: a service vehicle.
    kind            text        NOT NULL DEFAULT 'STORE' CHECK (kind IN ('STORE', 'SITE', 'VAN')),
    project_id      uuid,
    custodian       text,
    is_active       boolean     NOT NULL DEFAULT true,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, code),
    UNIQUE (tenant_id, legal_entity_id, id)
);

-- On hand per warehouse, at moving average cost. Kept by the stock service with every move.
CREATE TABLE stock_balances (
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    warehouse_id    uuid           NOT NULL,
    item_id         uuid           NOT NULL,
    quantity        numeric(18, 3) NOT NULL CHECK (quantity >= 0),
    value           numeric(18, 2) NOT NULL CHECK (value >= 0),
    PRIMARY KEY (warehouse_id, item_id),
    FOREIGN KEY (tenant_id, legal_entity_id, warehouse_id) REFERENCES warehouses (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    CHECK (quantity > 0 OR value = 0)
);
CREATE INDEX stock_balances_item_idx ON stock_balances (legal_entity_id, item_id);

-- ---------------------------------------------------------------------------
-- Serial numbers and cable reels
-- ---------------------------------------------------------------------------
CREATE TABLE serial_numbers (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    item_id         uuid           NOT NULL,
    serial          text           NOT NULL CHECK (length(trim(serial)) > 0),
    mac_address     text,
    imei            text,
    -- IN_STOCK in a warehouse; ISSUED to a project or customer; WRITTEN_OFF.
    status          text           NOT NULL DEFAULT 'IN_STOCK'
                    CHECK (status IN ('IN_STOCK', 'ISSUED', 'WRITTEN_OFF')),
    warehouse_id    uuid,
    project_id      uuid,
    unit_cost       numeric(18, 2) NOT NULL DEFAULT 0,
    received_at     date           NOT NULL,
    issued_at       date,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, warehouse_id) REFERENCES warehouses (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, item_id, serial),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK ((status = 'IN_STOCK') = (warehouse_id IS NOT NULL))
);
CREATE INDEX serial_numbers_lookup_idx ON serial_numbers (tenant_id, upper(serial));

CREATE TABLE cable_reels (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    item_id         uuid           NOT NULL,
    reel_number     text           NOT NULL CHECK (length(trim(reel_number)) > 0),
    warehouse_id    uuid           NOT NULL,
    initial_length  numeric(18, 3) NOT NULL CHECK (initial_length > 0),
    remaining       numeric(18, 3) NOT NULL CHECK (remaining >= 0),
    received_at     date           NOT NULL,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, warehouse_id) REFERENCES warehouses (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, item_id, reel_number),
    UNIQUE (tenant_id, legal_entity_id, id)
);

-- ---------------------------------------------------------------------------
-- Goods received notes
-- ---------------------------------------------------------------------------
CREATE TABLE goods_receipts (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         uuid           NOT NULL,
    legal_entity_id   uuid           NOT NULL,
    number            text           NOT NULL,
    supplier_id       uuid           NOT NULL,
    purchase_order_id uuid,
    warehouse_id      uuid           NOT NULL,
    receipt_date      date           NOT NULL,
    delivery_note     text,
    notes             text,
    total_value       numeric(18, 2) NOT NULL,
    -- Null when everything received was free of charge.
    journal_entry_id  uuid,
    created_by        uuid,
    created_at        timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, supplier_id) REFERENCES suppliers (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, purchase_order_id) REFERENCES purchase_orders (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, warehouse_id) REFERENCES warehouses (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, journal_entry_id) REFERENCES journal_entries (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id)
);
CREATE INDEX goods_receipts_po_idx ON goods_receipts (purchase_order_id) WHERE purchase_order_id IS NOT NULL;

CREATE TABLE goods_receipt_lines (
    id                     bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id              uuid           NOT NULL,
    legal_entity_id        uuid           NOT NULL,
    goods_receipt_id       uuid           NOT NULL,
    line_no                smallint       NOT NULL,
    purchase_order_line_id bigint REFERENCES purchase_order_lines (id),
    item_id                uuid           NOT NULL,
    quantity               numeric(18, 3) NOT NULL CHECK (quantity > 0),
    -- Net of VAT, in the company's base currency.
    unit_cost              numeric(18, 4) NOT NULL CHECK (unit_cost >= 0),
    value                  numeric(18, 2) NOT NULL CHECK (value >= 0),
    FOREIGN KEY (tenant_id, legal_entity_id, goods_receipt_id) REFERENCES goods_receipts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    UNIQUE (goods_receipt_id, line_no)
);
CREATE INDEX goods_receipt_lines_po_line_idx ON goods_receipt_lines (purchase_order_line_id)
    WHERE purchase_order_line_id IS NOT NULL;

-- ---------------------------------------------------------------------------
-- Issues, returns, transfers and adjustments
-- ---------------------------------------------------------------------------
CREATE TABLE stock_documents (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         uuid           NOT NULL,
    legal_entity_id   uuid           NOT NULL,
    number            text           NOT NULL,
    -- ISSUE: out to a project, a customer sale or internal use. RETURN: back from a project.
    -- TRANSFER: between warehouses. ADJUSTMENT: count differences, opening stock, write-offs.
    kind              text           NOT NULL CHECK (kind IN ('ISSUE', 'RETURN', 'TRANSFER', 'ADJUSTMENT')),
    doc_date          date           NOT NULL,
    warehouse_id      uuid           NOT NULL,
    to_warehouse_id   uuid,
    project_id        uuid,
    sales_invoice_id  uuid,
    -- The other side of the journal: the cost account for issues and returns, the
    -- adjustment account for adjustments.
    account_id        uuid,
    reference         text,
    notes             text,
    total_value       numeric(18, 2) NOT NULL,
    journal_entry_id  uuid,
    created_by        uuid,
    created_at        timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, warehouse_id) REFERENCES warehouses (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, to_warehouse_id) REFERENCES warehouses (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, sales_invoice_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, account_id) REFERENCES accounts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, journal_entry_id) REFERENCES journal_entries (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK ((kind = 'TRANSFER') = (to_warehouse_id IS NOT NULL)),
    CHECK (to_warehouse_id IS DISTINCT FROM warehouse_id),
    CHECK (kind <> 'RETURN' OR project_id IS NOT NULL)
);
CREATE INDEX stock_documents_project_idx ON stock_documents (project_id) WHERE project_id IS NOT NULL;

CREATE TABLE stock_document_lines (
    id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id         uuid           NOT NULL,
    legal_entity_id   uuid           NOT NULL,
    stock_document_id uuid           NOT NULL,
    line_no           smallint       NOT NULL,
    item_id           uuid           NOT NULL,
    -- Negative only on adjustments that take stock out.
    quantity          numeric(18, 3) NOT NULL CHECK (quantity <> 0),
    unit_cost         numeric(18, 4) NOT NULL CHECK (unit_cost >= 0),
    value             numeric(18, 2) NOT NULL,
    reel_id           uuid,
    FOREIGN KEY (tenant_id, legal_entity_id, stock_document_id) REFERENCES stock_documents (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, reel_id) REFERENCES cable_reels (tenant_id, legal_entity_id, id),
    UNIQUE (stock_document_id, line_no)
);

-- ---------------------------------------------------------------------------
-- Every movement, one row per item, warehouse and serial or reel. Never edited.
-- ---------------------------------------------------------------------------
CREATE TABLE stock_moves (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    move_date       date           NOT NULL,
    item_id         uuid           NOT NULL,
    warehouse_id    uuid           NOT NULL,
    -- Signed: positive into the warehouse, negative out of it.
    quantity        numeric(18, 3) NOT NULL CHECK (quantity <> 0),
    value           numeric(18, 2) NOT NULL,
    kind            text           NOT NULL CHECK (kind IN ('RECEIPT', 'ISSUE', 'RETURN', 'TRANSFER', 'ADJUSTMENT')),
    goods_receipt_id  uuid,
    stock_document_id uuid,
    project_id      uuid,
    serial_id       uuid,
    reel_id         uuid,
    created_by      uuid,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, warehouse_id) REFERENCES warehouses (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, goods_receipt_id) REFERENCES goods_receipts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, stock_document_id) REFERENCES stock_documents (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, serial_id) REFERENCES serial_numbers (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, reel_id) REFERENCES cable_reels (tenant_id, legal_entity_id, id),
    CHECK ((goods_receipt_id IS NULL) <> (stock_document_id IS NULL))
);
CREATE INDEX stock_moves_item_idx ON stock_moves (legal_entity_id, item_id, move_date);
CREATE INDEX stock_moves_project_idx ON stock_moves (project_id) WHERE project_id IS NOT NULL;
CREATE INDEX stock_moves_serial_idx ON stock_moves (serial_id) WHERE serial_id IS NOT NULL;

-- ---------------------------------------------------------------------------
-- Row-level security, grants and permissions
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['items', 'warehouses', 'stock_balances', 'serial_numbers', 'cable_reels',
                             'goods_receipts', 'goods_receipt_lines', 'stock_documents', 'stock_document_lines',
                             'stock_moves'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE ON items, warehouses, stock_balances, serial_numbers, cable_reels TO erp_app;
-- Receipts and stock documents are written once (the header's total and journal are filled
-- in as it is posted); their lines and the moves are a record, added to and never edited.
GRANT SELECT, INSERT, UPDATE ON goods_receipts, stock_documents TO erp_app;
GRANT SELECT, INSERT ON goods_receipt_lines, stock_document_lines, stock_moves TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['inventory.read', 'inventory.manage', 'inventory.adjust']);
SELECT migration_grant_role_permissions('VIEWER', ARRAY['inventory.read']);
