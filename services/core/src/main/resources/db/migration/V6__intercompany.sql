-- Phase 1e: intercompany transactions between companies of the same group.
--
-- When one company invoices another (a customer linked to a group company), the buyer
-- gets a matching draft supplier bill linked to the seller's invoice. The buyer checks the
-- expense accounts and posts it; it must still agree with the invoice. A credit note on a
-- group invoice credits the buyer's matching posted bill in the same transaction, so both
-- sets of books move together. Settlement uses ordinary receipts and payments.

ALTER TABLE supplier_bills
    ADD COLUMN source_entity_id  uuid,
    ADD COLUMN source_invoice_id uuid,
    ADD CONSTRAINT supplier_bills_source_invoice_fk FOREIGN KEY (tenant_id, source_entity_id, source_invoice_id)
        REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    ADD CONSTRAINT supplier_bills_source_pair CHECK ((source_entity_id IS NULL) = (source_invoice_id IS NULL)),
    ADD CONSTRAINT supplier_bills_source_other_entity CHECK (source_entity_id IS DISTINCT FROM legal_entity_id);

-- One live matching bill per group invoice; a cancelled draft can be recreated.
CREATE UNIQUE INDEX supplier_bills_one_per_source_invoice ON supplier_bills (tenant_id, source_invoice_id)
    WHERE source_invoice_id IS NOT NULL AND status <> 'CANCELLED';

-- The link is fixed once set.
CREATE FUNCTION supplier_bill_source_fixed() RETURNS trigger
    LANGUAGE plpgsql
AS $$
BEGIN
    IF (NEW.source_entity_id, NEW.source_invoice_id) IS DISTINCT FROM (OLD.source_entity_id, OLD.source_invoice_id) THEN
        RAISE EXCEPTION 'The group invoice a bill was created from cannot be changed'
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER supplier_bill_source_fixed BEFORE UPDATE ON supplier_bills
    FOR EACH ROW EXECUTE FUNCTION supplier_bill_source_fixed();

-- Credits applied to a buyer's bill because the seller issued a credit note.
CREATE TABLE intercompany_credits (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        uuid           NOT NULL,
    legal_entity_id  uuid           NOT NULL,
    bill_id          uuid           NOT NULL,
    source_entity_id uuid           NOT NULL,
    credit_note_id   uuid           NOT NULL,
    amount           numeric(18, 2) NOT NULL CHECK (amount > 0),
    journal_entry_id uuid           NOT NULL,
    created_at       timestamptz    NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, bill_id) REFERENCES supplier_bills (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, source_entity_id, credit_note_id) REFERENCES sales_invoices (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, journal_entry_id) REFERENCES journal_entries (tenant_id, legal_entity_id, id),
    UNIQUE (credit_note_id)
);

ALTER TABLE intercompany_credits ENABLE ROW LEVEL SECURITY;
ALTER TABLE intercompany_credits FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON intercompany_credits USING (tenant_id = app_current_tenant())
    WITH CHECK (tenant_id = app_current_tenant());

GRANT SELECT, INSERT ON intercompany_credits TO erp_app;
