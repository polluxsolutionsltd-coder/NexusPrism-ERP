-- Phase 1c: purchasing and payables.
--
-- Suppliers are shared by every company in the group. Purchase orders need approval
-- before they are sent. Supplier bills are drafts until posted; posting writes the journal
-- and freezes the bill. Payments are allocated to posted bills and can withhold VAT and
-- income tax, which the company then owes to KRA as a withholding agent.

CREATE TABLE suppliers (
    id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id          uuid        NOT NULL REFERENCES tenants (id),
    code               text        NOT NULL CHECK (code ~ '^[A-Z0-9_-]{2,20}$'),
    name               text        NOT NULL,
    kra_pin            text CHECK (kra_pin ~ '^[A-Z][0-9]{9}[A-Z]$'),
    email              text,
    phone              text,
    address            text,
    bank_details       text,
    currency           char(3)     NOT NULL DEFAULT 'KES',
    payment_terms_days int         NOT NULL DEFAULT 30 CHECK (payment_terms_days BETWEEN 0 AND 365),
    internal_entity_id uuid,
    is_active          boolean     NOT NULL DEFAULT true,
    created_at         timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, internal_entity_id) REFERENCES legal_entities (tenant_id, id),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id)
);
CREATE UNIQUE INDEX suppliers_one_per_internal_entity ON suppliers (tenant_id, internal_entity_id)
    WHERE internal_entity_id IS NOT NULL;

-- ---------------------------------------------------------------------------
-- Purchase orders
-- ---------------------------------------------------------------------------
CREATE TABLE purchase_orders (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    number          text           NOT NULL,
    supplier_id     uuid           NOT NULL,
    order_date      date           NOT NULL,
    expected_date   date,
    currency        char(3)        NOT NULL,
    exchange_rate   numeric(18, 6) NOT NULL CHECK (exchange_rate > 0),
    status          text           NOT NULL DEFAULT 'DRAFT'
                    CHECK (status IN ('DRAFT', 'APPROVED', 'CLOSED', 'CANCELLED')),
    reference       text,
    notes           text,
    subtotal        numeric(18, 2) NOT NULL DEFAULT 0,
    tax_total       numeric(18, 2) NOT NULL DEFAULT 0,
    total           numeric(18, 2) NOT NULL DEFAULT 0,
    approved_by     uuid,
    approved_at     timestamptz,
    created_by      uuid,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, supplier_id) REFERENCES suppliers (tenant_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK (status <> 'APPROVED' OR approved_by IS NOT NULL)
);

CREATE TABLE purchase_order_lines (
    id                 bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id          uuid           NOT NULL,
    legal_entity_id    uuid           NOT NULL,
    purchase_order_id  uuid           NOT NULL,
    line_no            smallint       NOT NULL,
    item_code          text,
    description        text           NOT NULL,
    quantity           numeric(18, 3) NOT NULL CHECK (quantity > 0),
    unit_price         numeric(18, 4) NOT NULL CHECK (unit_price >= 0),
    discount_percent   numeric(5, 2)  NOT NULL DEFAULT 0 CHECK (discount_percent BETWEEN 0 AND 100),
    tax_code           char(1)        NOT NULL CHECK (tax_code IN ('A', 'B', 'C', 'D', 'E')),
    business_line_id   uuid,
    expense_account_id uuid,
    net_amount         numeric(18, 2) NOT NULL,
    tax_amount         numeric(18, 2) NOT NULL,
    FOREIGN KEY (tenant_id, legal_entity_id, purchase_order_id) REFERENCES purchase_orders (tenant_id, legal_entity_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, expense_account_id) REFERENCES accounts (tenant_id, legal_entity_id, id),
    UNIQUE (purchase_order_id, line_no)
);

-- ---------------------------------------------------------------------------
-- Supplier bills
-- ---------------------------------------------------------------------------
CREATE TABLE supplier_bills (
    id                      uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id               uuid           NOT NULL,
    legal_entity_id         uuid           NOT NULL,
    -- Our own reference: DRAFT-... until posted, then BILL-000001.
    number                  text           NOT NULL,
    supplier_id             uuid           NOT NULL,
    supplier_invoice_number text           NOT NULL,
    bill_date               date           NOT NULL,
    due_date                date           NOT NULL,
    currency                char(3)        NOT NULL,
    exchange_rate           numeric(18, 6) NOT NULL CHECK (exchange_rate > 0),
    status                  text           NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'POSTED', 'CANCELLED')),
    purchase_order_id       uuid,
    notes                   text,
    subtotal                numeric(18, 2) NOT NULL DEFAULT 0,
    tax_total               numeric(18, 2) NOT NULL DEFAULT 0,
    total                   numeric(18, 2) NOT NULL DEFAULT 0,
    amount_paid             numeric(18, 2) NOT NULL DEFAULT 0 CHECK (amount_paid >= 0),
    -- Kept for symmetry with sales invoices (supplier credit notes come later).
    amount_credited         numeric(18, 2) NOT NULL DEFAULT 0 CHECK (amount_credited >= 0),
    payable_account_id      uuid,
    journal_entry_id        uuid,
    posted_at               timestamptz,
    created_by              uuid,
    created_at              timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, supplier_id) REFERENCES suppliers (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, purchase_order_id) REFERENCES purchase_orders (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, payable_account_id) REFERENCES accounts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, journal_entry_id) REFERENCES journal_entries (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, id),
    CHECK (amount_paid + amount_credited <= total),
    CHECK (status <> 'POSTED' OR journal_entry_id IS NOT NULL)
);
-- The same supplier invoice cannot be entered twice for a company (cancelled drafts aside).
CREATE UNIQUE INDEX supplier_bills_no_duplicates ON supplier_bills
    (tenant_id, legal_entity_id, supplier_id, lower(supplier_invoice_number)) WHERE status <> 'CANCELLED';

CREATE TABLE supplier_bill_lines (
    id                 bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id          uuid           NOT NULL,
    legal_entity_id    uuid           NOT NULL,
    bill_id            uuid           NOT NULL,
    line_no            smallint       NOT NULL,
    item_code          text,
    description        text           NOT NULL,
    quantity           numeric(18, 3) NOT NULL CHECK (quantity > 0),
    unit_price         numeric(18, 4) NOT NULL CHECK (unit_price >= 0),
    discount_percent   numeric(5, 2)  NOT NULL DEFAULT 0 CHECK (discount_percent BETWEEN 0 AND 100),
    tax_code           char(1)        NOT NULL CHECK (tax_code IN ('A', 'B', 'C', 'D', 'E')),
    business_line_id   uuid,
    expense_account_id uuid,
    net_amount         numeric(18, 2) NOT NULL,
    tax_amount         numeric(18, 2) NOT NULL,
    FOREIGN KEY (tenant_id, legal_entity_id, bill_id) REFERENCES supplier_bills (tenant_id, legal_entity_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, expense_account_id) REFERENCES accounts (tenant_id, legal_entity_id, id),
    UNIQUE (bill_id, line_no)
);

CREATE FUNCTION supplier_bill_freeze() RETURNS trigger
    LANGUAGE plpgsql
AS $$
BEGIN
    IF OLD.status <> 'DRAFT' AND (
           (NEW.number, NEW.supplier_id, NEW.supplier_invoice_number, NEW.bill_date, NEW.due_date, NEW.currency,
            NEW.exchange_rate, NEW.subtotal, NEW.tax_total, NEW.total, NEW.legal_entity_id, NEW.status,
            NEW.journal_entry_id, NEW.payable_account_id)
           IS DISTINCT FROM
           (OLD.number, OLD.supplier_id, OLD.supplier_invoice_number, OLD.bill_date, OLD.due_date, OLD.currency,
            OLD.exchange_rate, OLD.subtotal, OLD.tax_total, OLD.total, OLD.legal_entity_id, OLD.status,
            OLD.journal_entry_id, OLD.payable_account_id)) THEN
        RAISE EXCEPTION 'Bill % is % and can no longer be changed', OLD.number, lower(OLD.status)
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER supplier_bill_freeze BEFORE UPDATE ON supplier_bills
    FOR EACH ROW EXECUTE FUNCTION supplier_bill_freeze();

CREATE FUNCTION supplier_bill_lines_freeze() RETURNS trigger
    LANGUAGE plpgsql
AS $$
DECLARE
    parent_status text;
BEGIN
    SELECT status INTO parent_status FROM supplier_bills WHERE id = coalesce(NEW.bill_id, OLD.bill_id);
    IF parent_status IS DISTINCT FROM 'DRAFT' THEN
        RAISE EXCEPTION 'Lines of a % bill cannot be changed', lower(coalesce(parent_status, 'missing'))
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN coalesce(NEW, OLD);
END
$$;
CREATE TRIGGER supplier_bill_lines_freeze BEFORE INSERT OR UPDATE OR DELETE ON supplier_bill_lines
    FOR EACH ROW EXECUTE FUNCTION supplier_bill_lines_freeze();

-- ---------------------------------------------------------------------------
-- Supplier payments and their allocation to bills
-- ---------------------------------------------------------------------------
CREATE TABLE supplier_payments (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        uuid           NOT NULL,
    legal_entity_id  uuid           NOT NULL,
    number           text           NOT NULL,
    supplier_id      uuid           NOT NULL,
    payment_date     date           NOT NULL,
    currency         char(3)        NOT NULL,
    exchange_rate    numeric(18, 6) NOT NULL CHECK (exchange_rate > 0),
    method           text           NOT NULL CHECK (method IN ('BANK_TRANSFER', 'MPESA', 'CHEQUE', 'CASH')),
    reference        text,
    bank_account_id  uuid           NOT NULL,
    -- Cash paid, plus what we withheld and owe to KRA on the supplier's behalf.
    amount           numeric(18, 2) NOT NULL CHECK (amount >= 0),
    withheld_vat     numeric(18, 2) NOT NULL DEFAULT 0 CHECK (withheld_vat >= 0),
    withheld_tax     numeric(18, 2) NOT NULL DEFAULT 0 CHECK (withheld_tax >= 0),
    journal_entry_id uuid           NOT NULL,
    created_by       uuid,
    created_at       timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, supplier_id) REFERENCES suppliers (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, bank_account_id) REFERENCES accounts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, journal_entry_id) REFERENCES journal_entries (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK (amount + withheld_vat + withheld_tax > 0)
);

CREATE TABLE payment_allocations (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    payment_id      uuid           NOT NULL,
    bill_id         uuid           NOT NULL,
    amount          numeric(18, 2) NOT NULL CHECK (amount > 0),
    FOREIGN KEY (tenant_id, legal_entity_id, payment_id) REFERENCES supplier_payments (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, bill_id) REFERENCES supplier_bills (tenant_id, legal_entity_id, id),
    UNIQUE (payment_id, bill_id)
);

-- ---------------------------------------------------------------------------
-- Row-level security and grants
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['suppliers', 'purchase_orders', 'purchase_order_lines', 'supplier_bills',
                             'supplier_bill_lines', 'supplier_payments', 'payment_allocations'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE ON suppliers, purchase_orders, supplier_bills TO erp_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON purchase_order_lines, supplier_bill_lines TO erp_app;
GRANT SELECT, INSERT ON supplier_payments, payment_allocations TO erp_app;

SELECT migration_grant_role_permissions('ADMIN',
    ARRAY['purchasing.read', 'purchasing.manage', 'purchasing.approve', 'purchasing.post']);
SELECT migration_grant_role_permissions('VIEWER', ARRAY['purchasing.read']);
