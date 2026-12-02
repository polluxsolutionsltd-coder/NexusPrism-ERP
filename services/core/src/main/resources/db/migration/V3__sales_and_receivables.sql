-- Phase 1b: sales and receivables.
--
-- Customers are shared by every company in the group. Quotations, invoices, credit notes
-- and receipts belong to one company. Invoices are drafts until posted; posting writes the
-- journal, after which the database refuses changes to the invoice's amounts and lines.
--
-- Tax codes follow KRA eTIMS tax types:
--   A exempt, B 16% VAT, C zero-rated, D non-VAT, E 8% VAT.

CREATE TABLE customers (
    id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id          uuid        NOT NULL REFERENCES tenants (id),
    code               text        NOT NULL CHECK (code ~ '^[A-Z0-9_-]{2,20}$'),
    name               text        NOT NULL,
    kra_pin            text CHECK (kra_pin ~ '^[A-Z][0-9]{9}[A-Z]$'),
    email              text,
    phone              text,
    address            text,
    currency           char(3)     NOT NULL DEFAULT 'KES',
    payment_terms_days int         NOT NULL DEFAULT 30 CHECK (payment_terms_days BETWEEN 0 AND 365),
    -- Set when the customer is another company of the same group (intercompany).
    internal_entity_id uuid,
    is_active          boolean     NOT NULL DEFAULT true,
    created_at         timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, internal_entity_id) REFERENCES legal_entities (tenant_id, id),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id)
);
CREATE UNIQUE INDEX customers_one_per_internal_entity ON customers (tenant_id, internal_entity_id)
    WHERE internal_entity_id IS NOT NULL;

-- ---------------------------------------------------------------------------
-- Quotations
-- ---------------------------------------------------------------------------
CREATE TABLE quotations (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    number          text           NOT NULL,
    customer_id     uuid           NOT NULL,
    quote_date      date           NOT NULL,
    valid_until     date           NOT NULL,
    currency        char(3)        NOT NULL,
    exchange_rate   numeric(18, 6) NOT NULL CHECK (exchange_rate > 0),
    status          text           NOT NULL DEFAULT 'DRAFT'
                    CHECK (status IN ('DRAFT', 'SENT', 'ACCEPTED', 'DECLINED', 'INVOICED')),
    reference       text,
    notes           text,
    subtotal        numeric(18, 2) NOT NULL DEFAULT 0,
    tax_total       numeric(18, 2) NOT NULL DEFAULT 0,
    total           numeric(18, 2) NOT NULL DEFAULT 0,
    created_by      uuid,
    created_at      timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES customers (tenant_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, id)
);

CREATE TABLE quotation_lines (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id        uuid           NOT NULL,
    quotation_id     uuid           NOT NULL,
    line_no          smallint       NOT NULL,
    item_code        text,
    description      text           NOT NULL,
    quantity         numeric(18, 3) NOT NULL CHECK (quantity > 0),
    unit_price       numeric(18, 4) NOT NULL CHECK (unit_price >= 0),
    discount_percent numeric(5, 2)  NOT NULL DEFAULT 0 CHECK (discount_percent BETWEEN 0 AND 100),
    tax_code         char(1)        NOT NULL CHECK (tax_code IN ('A', 'B', 'C', 'D', 'E')),
    business_line_id uuid,
    net_amount       numeric(18, 2) NOT NULL,
    tax_amount       numeric(18, 2) NOT NULL,
    FOREIGN KEY (tenant_id, quotation_id) REFERENCES quotations (tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    UNIQUE (quotation_id, line_no)
);

-- ---------------------------------------------------------------------------
-- Sales invoices and credit notes
-- ---------------------------------------------------------------------------
CREATE TABLE sales_invoices (
    id                    uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id             uuid           NOT NULL,
    legal_entity_id       uuid           NOT NULL,
    -- Drafts are numbered DRAFT-...; the real number is given when posted.
    number                text           NOT NULL,
    kind                  text           NOT NULL DEFAULT 'INVOICE' CHECK (kind IN ('INVOICE', 'CREDIT_NOTE')),
    customer_id           uuid           NOT NULL,
    invoice_date          date           NOT NULL,
    due_date              date           NOT NULL,
    currency              char(3)        NOT NULL,
    exchange_rate         numeric(18, 6) NOT NULL CHECK (exchange_rate > 0),
    status                text           NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'POSTED', 'CANCELLED')),
    quotation_id          uuid,
    original_invoice_id   uuid,
    reference             text,
    notes                 text,
    subtotal              numeric(18, 2) NOT NULL DEFAULT 0,
    tax_total             numeric(18, 2) NOT NULL DEFAULT 0,
    total                 numeric(18, 2) NOT NULL DEFAULT 0,
    -- Settled by receipts, and reduced by credit notes; both in the invoice currency.
    amount_paid           numeric(18, 2) NOT NULL DEFAULT 0 CHECK (amount_paid >= 0),
    amount_credited       numeric(18, 2) NOT NULL DEFAULT 0 CHECK (amount_credited >= 0),
    receivable_account_id uuid,
    journal_entry_id      uuid,
    posted_at             timestamptz,
    created_by            uuid,
    created_at            timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES customers (tenant_id, id),
    FOREIGN KEY (tenant_id, quotation_id) REFERENCES quotations (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, original_invoice_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, receivable_account_id) REFERENCES accounts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, journal_entry_id) REFERENCES journal_entries (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, id),
    CHECK (amount_paid + amount_credited <= total),
    CHECK ((kind = 'CREDIT_NOTE') = (original_invoice_id IS NOT NULL)),
    CHECK (status <> 'POSTED' OR journal_entry_id IS NOT NULL)
);
CREATE INDEX sales_invoices_customer_idx ON sales_invoices (tenant_id, customer_id);

CREATE TABLE sales_invoice_lines (
    id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id         uuid           NOT NULL,
    legal_entity_id   uuid           NOT NULL,
    invoice_id        uuid           NOT NULL,
    line_no           smallint       NOT NULL,
    item_code         text,
    description       text           NOT NULL,
    quantity          numeric(18, 3) NOT NULL CHECK (quantity > 0),
    unit_price        numeric(18, 4) NOT NULL CHECK (unit_price >= 0),
    discount_percent  numeric(5, 2)  NOT NULL DEFAULT 0 CHECK (discount_percent BETWEEN 0 AND 100),
    tax_code          char(1)        NOT NULL CHECK (tax_code IN ('A', 'B', 'C', 'D', 'E')),
    business_line_id  uuid,
    income_account_id uuid,
    net_amount        numeric(18, 2) NOT NULL,
    tax_amount        numeric(18, 2) NOT NULL,
    FOREIGN KEY (tenant_id, legal_entity_id, invoice_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, income_account_id) REFERENCES accounts (tenant_id, legal_entity_id, id),
    UNIQUE (invoice_id, line_no)
);

-- Once posted, an invoice's identity, amounts and lines are frozen. Only the settlement
-- columns (amount_paid, amount_credited) may still change.
CREATE FUNCTION sales_invoice_freeze() RETURNS trigger
    LANGUAGE plpgsql
AS $$
BEGIN
    IF OLD.status <> 'DRAFT' AND (
           (NEW.number, NEW.kind, NEW.customer_id, NEW.invoice_date, NEW.due_date, NEW.currency, NEW.exchange_rate,
            NEW.subtotal, NEW.tax_total, NEW.total, NEW.legal_entity_id, NEW.status, NEW.journal_entry_id,
            NEW.receivable_account_id, NEW.original_invoice_id)
           IS DISTINCT FROM
           (OLD.number, OLD.kind, OLD.customer_id, OLD.invoice_date, OLD.due_date, OLD.currency, OLD.exchange_rate,
            OLD.subtotal, OLD.tax_total, OLD.total, OLD.legal_entity_id, OLD.status, OLD.journal_entry_id,
            OLD.receivable_account_id, OLD.original_invoice_id)) THEN
        RAISE EXCEPTION 'Invoice % is % and can no longer be changed', OLD.number, lower(OLD.status)
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER sales_invoice_freeze BEFORE UPDATE ON sales_invoices
    FOR EACH ROW EXECUTE FUNCTION sales_invoice_freeze();

CREATE FUNCTION sales_invoice_lines_freeze() RETURNS trigger
    LANGUAGE plpgsql
AS $$
DECLARE
    parent_status text;
BEGIN
    SELECT status INTO parent_status FROM sales_invoices
     WHERE id = coalesce(NEW.invoice_id, OLD.invoice_id);
    IF parent_status IS DISTINCT FROM 'DRAFT' THEN
        RAISE EXCEPTION 'Lines of a % invoice cannot be changed', lower(coalesce(parent_status, 'missing'))
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN coalesce(NEW, OLD);
END
$$;
CREATE TRIGGER sales_invoice_lines_freeze BEFORE INSERT OR UPDATE OR DELETE ON sales_invoice_lines
    FOR EACH ROW EXECUTE FUNCTION sales_invoice_lines_freeze();

-- ---------------------------------------------------------------------------
-- Customer receipts and their allocation to invoices
-- ---------------------------------------------------------------------------
CREATE TABLE customer_receipts (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        uuid           NOT NULL,
    legal_entity_id  uuid           NOT NULL,
    number           text           NOT NULL,
    customer_id      uuid           NOT NULL,
    receipt_date     date           NOT NULL,
    currency         char(3)        NOT NULL,
    exchange_rate    numeric(18, 6) NOT NULL CHECK (exchange_rate > 0),
    method           text           NOT NULL CHECK (method IN ('BANK_TRANSFER', 'MPESA', 'CHEQUE', 'CASH')),
    reference        text,
    bank_account_id  uuid           NOT NULL,
    -- Cash received, plus what the customer withheld and paid to KRA on our behalf.
    amount           numeric(18, 2) NOT NULL CHECK (amount >= 0),
    withheld_vat     numeric(18, 2) NOT NULL DEFAULT 0 CHECK (withheld_vat >= 0),
    withheld_tax     numeric(18, 2) NOT NULL DEFAULT 0 CHECK (withheld_tax >= 0),
    journal_entry_id uuid           NOT NULL,
    created_by       uuid,
    created_at       timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES customers (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, bank_account_id) REFERENCES accounts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, journal_entry_id) REFERENCES journal_entries (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK (amount + withheld_vat + withheld_tax > 0)
);

CREATE TABLE receipt_allocations (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    receipt_id      uuid           NOT NULL,
    invoice_id      uuid           NOT NULL,
    amount          numeric(18, 2) NOT NULL CHECK (amount > 0),
    FOREIGN KEY (tenant_id, legal_entity_id, receipt_id) REFERENCES customer_receipts (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, invoice_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    UNIQUE (receipt_id, invoice_id)
);

-- ---------------------------------------------------------------------------
-- Row-level security and grants
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['customers', 'quotations', 'quotation_lines', 'sales_invoices', 'sales_invoice_lines',
                             'customer_receipts', 'receipt_allocations'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE ON customers, quotations, sales_invoices TO erp_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON quotation_lines, sales_invoice_lines TO erp_app;
-- Receipts are posted documents: corrections are made with new documents.
GRANT SELECT, INSERT ON customer_receipts, receipt_allocations TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['sales.read', 'sales.manage', 'sales.post']);
SELECT migration_grant_role_permissions('VIEWER', ARRAY['sales.read']);
