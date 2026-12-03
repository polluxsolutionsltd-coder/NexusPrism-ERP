-- Company profiles: the contact details and logo printed on every document a company issues.

ALTER TABLE legal_entities
    ADD COLUMN address         text,
    ADD COLUMN phone           text,
    ADD COLUMN email           text,
    ADD COLUMN website         text,
    -- Bank or M-Pesa details printed at the foot of invoices.
    ADD COLUMN payment_details text;

-- Kept apart from legal_entities so listing companies never reads image bytes. The app
-- stores logos as JPEG no wider than 900 px, so a row is tens of kilobytes.
CREATE TABLE legal_entity_logos (
    legal_entity_id uuid PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    content_type    text        NOT NULL CHECK (content_type IN ('image/jpeg', 'image/png')),
    image           bytea       NOT NULL CHECK (octet_length(image) <= 1048576),
    width           int         NOT NULL,
    height          int         NOT NULL,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id)
);

ALTER TABLE legal_entity_logos ENABLE ROW LEVEL SECURITY;
ALTER TABLE legal_entity_logos FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON legal_entity_logos USING (tenant_id = app_current_tenant())
    WITH CHECK (tenant_id = app_current_tenant());

GRANT SELECT, INSERT, UPDATE, DELETE ON legal_entity_logos TO erp_app;
