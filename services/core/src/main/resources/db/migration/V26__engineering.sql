-- Phase 5, part 1: engineering. Products the companies design (hardware, firmware, software
-- and whole systems), their bills of materials by revision, engineering change orders, and
-- firmware releases.
--
-- A product's BOM is kept by revision (A, B, C ...). Only one revision is released at a
-- time; changes are drafted on a new revision and released through an approved engineering
-- change order (ECO), which supersedes the old revision. A BOM line is a stock item, another
-- product (a sub-assembly, giving a multi-level BOM), or a firmware product, optionally
-- pinned to one firmware release.

CREATE TABLE products (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    code            text        NOT NULL CHECK (code ~ '^[A-Z0-9][A-Z0-9_./-]{1,39}$'),
    name            text        NOT NULL CHECK (length(trim(name)) > 0),
    description     text,
    kind            text        NOT NULL DEFAULT 'HARDWARE' CHECK (kind IN ('HARDWARE', 'FIRMWARE', 'SOFTWARE', 'SYSTEM')),
    -- DESIGN while being developed, ACTIVE once in production, OBSOLETE when no longer built.
    lifecycle       text        NOT NULL DEFAULT 'DESIGN' CHECK (lifecycle IN ('DESIGN', 'ACTIVE', 'OBSOLETE')),
    -- The stock item a finished unit is sold and installed as, when there is one.
    item_id         uuid,
    -- Where the source lives, for firmware and software.
    repository_url  text,
    business_line_id uuid,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES legal_entities (tenant_id, id),
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    FOREIGN KEY (tenant_id, business_line_id) REFERENCES business_lines (tenant_id, id),
    UNIQUE (tenant_id, legal_entity_id, code),
    UNIQUE (tenant_id, legal_entity_id, id)
);

CREATE TABLE firmware_releases (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    product_id      uuid        NOT NULL,
    version         text        NOT NULL CHECK (version ~ '^[0-9A-Za-z][0-9A-Za-z.+_-]{0,39}$'),
    git_tag         text,
    git_commit      text        CHECK (git_commit ~ '^[0-9a-f]{7,40}$'),
    -- SHA-256 of the image that is flashed, so a unit's firmware can be checked.
    checksum        text        CHECK (checksum ~ '^[0-9a-f]{64}$'),
    release_notes   text,
    status          text        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'RELEASED', 'WITHDRAWN')),
    released_at     timestamptz,
    released_by     uuid,
    withdrawn_reason text,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, product_id) REFERENCES products (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, product_id, version),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK ((status = 'DRAFT') = (released_at IS NULL)),
    CHECK (status <> 'WITHDRAWN' OR withdrawn_reason IS NOT NULL)
);

CREATE TABLE bom_revisions (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    product_id      uuid        NOT NULL,
    revision        text        NOT NULL CHECK (revision ~ '^[A-Z0-9][A-Z0-9.-]{0,9}$'),
    status          text        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'RELEASED', 'SUPERSEDED')),
    notes           text,
    released_at     timestamptz,
    released_by     uuid,
    eco_id          uuid,
    created_by      uuid,
    created_at      timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, product_id) REFERENCES products (tenant_id, legal_entity_id, id)
        ON DELETE CASCADE,
    UNIQUE (tenant_id, product_id, revision),
    UNIQUE (tenant_id, legal_entity_id, id)
);
CREATE UNIQUE INDEX bom_revisions_one_released ON bom_revisions (product_id) WHERE status = 'RELEASED';

CREATE TABLE bom_lines (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           uuid           NOT NULL,
    legal_entity_id     uuid           NOT NULL,
    revision_id         uuid           NOT NULL,
    position            integer        NOT NULL CHECK (position > 0),
    item_id             uuid,
    component_product_id uuid,
    firmware_release_id uuid,
    quantity            numeric(18, 4) NOT NULL CHECK (quantity > 0),
    -- Where it goes on the board or in the unit, e.g. "R1, R4" or "Rack U12".
    reference           text,
    notes               text,
    FOREIGN KEY (tenant_id, legal_entity_id, revision_id) REFERENCES bom_revisions (tenant_id, legal_entity_id, id)
        ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, component_product_id) REFERENCES products (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, firmware_release_id) REFERENCES firmware_releases (tenant_id, legal_entity_id, id),
    -- Exactly one of: a stock item, or a product (optionally with a firmware release pinned).
    CHECK ((item_id IS NULL) <> (component_product_id IS NULL)),
    CHECK (firmware_release_id IS NULL OR component_product_id IS NOT NULL),
    UNIQUE (revision_id, position)
);
CREATE INDEX bom_lines_component_idx ON bom_lines (component_product_id) WHERE component_product_id IS NOT NULL;
CREATE INDEX bom_lines_item_idx ON bom_lines (item_id) WHERE item_id IS NOT NULL;

CREATE TABLE engineering_changes (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        uuid        NOT NULL,
    legal_entity_id  uuid        NOT NULL,
    number           text        NOT NULL,
    product_id       uuid        NOT NULL,
    title            text        NOT NULL CHECK (length(trim(title)) > 0),
    reason           text        NOT NULL CHECK (length(trim(reason)) > 0),
    description      text,
    priority         text        NOT NULL DEFAULT 'NORMAL' CHECK (priority IN ('URGENT', 'NORMAL', 'LOW')),
    -- What to do with units already built or installed.
    disposition      text        NOT NULL DEFAULT 'NEXT_BUILD'
                     CHECK (disposition IN ('NEXT_BUILD', 'REWORK_STOCK', 'RETROFIT_FIELD')),
    from_revision_id uuid,
    to_revision_id   uuid        NOT NULL,
    status           text        NOT NULL DEFAULT 'DRAFT'
                     CHECK (status IN ('DRAFT', 'SUBMITTED', 'APPROVED', 'REJECTED', 'IMPLEMENTED', 'CANCELLED')),
    requested_by     uuid,
    submitted_at     timestamptz,
    decided_by       uuid,
    decided_at       timestamptz,
    decision_note    text,
    implemented_at   timestamptz,
    created_at       timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, product_id) REFERENCES products (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, from_revision_id) REFERENCES bom_revisions (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, to_revision_id) REFERENCES bom_revisions (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id)
);
CREATE INDEX engineering_changes_idx ON engineering_changes (legal_entity_id, status, created_at DESC);
-- A draft revision belongs to at most one open change.
CREATE UNIQUE INDEX engineering_changes_revision ON engineering_changes (to_revision_id)
    WHERE status NOT IN ('REJECTED', 'CANCELLED');

ALTER TABLE attachments DROP CONSTRAINT attachments_record_type_check;
ALTER TABLE attachments ADD CONSTRAINT attachments_record_type_check CHECK (record_type IN ('PROJECT', 'TENDER',
    'CUSTOMER', 'SUPPLIER', 'QUOTATION', 'INVOICE', 'PURCHASE_ORDER', 'BILL', 'EMPLOYEE', 'ASSET', 'SERVICE_CONTRACT',
    'TICKET', 'MAINTENANCE_VISIT', 'SERVICE_RETURN', 'PRODUCT', 'ENGINEERING_CHANGE', 'FIRMWARE_RELEASE'));

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['products', 'firmware_releases', 'bom_revisions', 'bom_lines', 'engineering_changes'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE, DELETE ON products, firmware_releases, bom_revisions, bom_lines, engineering_changes
    TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['engineering.read', 'engineering.manage', 'engineering.approve']);
SELECT migration_grant_role_permissions('VIEWER', ARRAY['engineering.read']);
