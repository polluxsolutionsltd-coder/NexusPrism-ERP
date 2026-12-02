-- Phase 1d: KRA eTIMS.
--
-- Every posted invoice and credit note of a company with eTIMS switched on is sent to KRA
-- through the company's Online Sales Control Unit (OSCU). Submission happens after the
-- invoice is committed, so a KRA outage never blocks invoicing: failed submissions stay
-- queued with their error and can be retried.

CREATE TABLE etims_settings (
    legal_entity_id         uuid PRIMARY KEY,
    tenant_id               uuid        NOT NULL,
    -- OFF: nothing is sent. SIMULATOR: a local stand-in signs invoices, for training and
    -- demos (receipts are marked as simulated). OSCU: sent to KRA at base_url.
    mode                    text        NOT NULL DEFAULT 'OFF' CHECK (mode IN ('OFF', 'SIMULATOR', 'OSCU')),
    branch_id               text        NOT NULL DEFAULT '00' CHECK (branch_id ~ '^[0-9]{2}$'),
    device_serial           text,
    base_url                text,
    -- Communication key issued by KRA when the device is initialised. Never returned by the API.
    cmc_key                 text,
    default_item_class_code text        NOT NULL DEFAULT '99000000',
    default_package_unit    text        NOT NULL DEFAULT 'NT',
    default_quantity_unit   text        NOT NULL DEFAULT 'U',
    updated_at              timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    CHECK (mode <> 'OSCU' OR (base_url IS NOT NULL AND cmc_key IS NOT NULL))
);

CREATE TABLE etims_submissions (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        uuid        NOT NULL,
    legal_entity_id  uuid        NOT NULL,
    invoice_id       uuid        NOT NULL,
    mode             text        NOT NULL CHECK (mode IN ('SIMULATOR', 'OSCU')),
    -- eTIMS invoice numbers are whole numbers, unique per branch across sales and refunds.
    etims_number     bigint      NOT NULL,
    status           text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SUBMITTED', 'FAILED')),
    attempts         int         NOT NULL DEFAULT 0,
    last_error       text,
    request          jsonb,
    response         jsonb,
    -- Signature data returned by the control unit; printed on the invoice.
    receipt_number   bigint,
    total_receipt_number bigint,
    internal_data    text,
    receipt_signature text,
    sdc_id           text,
    mrc_number       text,
    signed_at        timestamptz,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, invoice_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    UNIQUE (invoice_id),
    UNIQUE (tenant_id, legal_entity_id, etims_number),
    CHECK (status <> 'SUBMITTED' OR receipt_signature IS NOT NULL)
);
CREATE INDEX etims_submissions_status_idx ON etims_submissions (tenant_id, legal_entity_id, status);

-- A signed submission is final.
CREATE FUNCTION etims_submission_freeze() RETURNS trigger
    LANGUAGE plpgsql
AS $$
BEGIN
    IF OLD.status = 'SUBMITTED' THEN
        RAISE EXCEPTION 'eTIMS submission for invoice % is already signed', OLD.invoice_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER etims_submission_freeze BEFORE UPDATE ON etims_submissions
    FOR EACH ROW EXECUTE FUNCTION etims_submission_freeze();

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['etims_settings', 'etims_submissions'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE ON etims_settings, etims_submissions TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['etims.manage']);
