-- Attachments: files prepared elsewhere (architecture designs, proposals, scoping documents,
-- drawings, contracts, photos...) kept on a project, tender, customer, supplier or ERP document.
--
-- On a project or tender a file can belong to a stage, e.g. the architecture design under
-- Design, or the proposal under Scoping and proposal.
--
-- The files are kept in the database rather than on the server's disk, because hosted
-- servers such as Render's lose their disk on every restart or deploy, and the database is
-- already backed up with everything else.

CREATE TABLE attachments (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL REFERENCES tenants (id),
    -- The company of the record; empty for customers and suppliers, which the group shares.
    legal_entity_id uuid,
    record_type     text        NOT NULL CHECK (record_type IN ('PROJECT', 'TENDER', 'CUSTOMER', 'SUPPLIER',
                        'QUOTATION', 'INVOICE', 'PURCHASE_ORDER', 'BILL')),
    record_id       uuid        NOT NULL,
    -- The project or tender stage the file belongs to, if any.
    stage           text,
    category        text        NOT NULL,
    title           text        NOT NULL CHECK (length(trim(title)) > 0),
    file_name       text        NOT NULL CHECK (length(trim(file_name)) > 0),
    content_type    text        NOT NULL,
    size_bytes      bigint      NOT NULL CHECK (size_bytes > 0),
    sha256          text        NOT NULL,
    notes           text,
    uploaded_by     uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    UNIQUE (tenant_id, id)
);
CREATE INDEX attachments_record_idx ON attachments (record_type, record_id, created_at);

-- Kept apart so listing attachments never reads file bytes.
CREATE TABLE attachment_files (
    attachment_id uuid PRIMARY KEY,
    tenant_id     uuid  NOT NULL,
    data          bytea NOT NULL CHECK (octet_length(data) <= 26214400),
    FOREIGN KEY (tenant_id, attachment_id) REFERENCES attachments (tenant_id, id) ON DELETE CASCADE
);

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['attachments', 'attachment_files'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE, DELETE ON attachments, attachment_files TO erp_app;
