-- Structured cabling and data centre builds, test and calibration certificates, and digital
-- handover.
--
-- A build is laid out in zones (data halls, comms rooms, floors), each with the power and
-- cooling it can supply. Racks sit in zones and hold equipment by U position, each piece with
-- its power draw, so the load on every rack and zone can be checked against capacity. The
-- port schedule lists every cable link, from panel port to outlet, with its media, length and
-- test status. Certificates record cable tests, instrument calibrations and commissioning
-- results; a passing cable test marks its links tested. The handover gathers the
-- certificates and is signed on screen by the customer.

CREATE TABLE build_zones (
    id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           uuid          NOT NULL,
    legal_entity_id     uuid          NOT NULL,
    project_id          uuid          NOT NULL,
    code                text          NOT NULL CHECK (length(trim(code)) > 0),
    name                text          NOT NULL CHECK (length(trim(name)) > 0),
    kind                text          NOT NULL DEFAULT 'COMMS_ROOM'
                        CHECK (kind IN ('DATA_HALL', 'COMMS_ROOM', 'FLOOR', 'OUTDOOR', 'OTHER')),
    -- What the zone can supply, in kW.
    power_capacity_kw   numeric(9, 2) CHECK (power_capacity_kw >= 0),
    cooling_capacity_kw numeric(9, 2) CHECK (cooling_capacity_kw >= 0),
    notes               text,
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    UNIQUE (project_id, code),
    UNIQUE (tenant_id, legal_entity_id, id)
);

CREATE TABLE build_racks (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid          NOT NULL,
    legal_entity_id uuid          NOT NULL,
    project_id      uuid          NOT NULL,
    zone_id         uuid          NOT NULL,
    code            text          NOT NULL CHECK (length(trim(code)) > 0),
    units           integer       NOT NULL DEFAULT 42 CHECK (units BETWEEN 1 AND 60),
    -- The power the rack's feeds are rated for, in kW.
    power_budget_kw numeric(9, 2) CHECK (power_budget_kw >= 0),
    notes           text,
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, zone_id) REFERENCES build_zones (tenant_id, legal_entity_id, id),
    UNIQUE (project_id, code),
    UNIQUE (tenant_id, legal_entity_id, id)
);

CREATE TABLE build_rack_items (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    rack_id         uuid        NOT NULL,
    -- The lowest U the item occupies, counted from 1 at the bottom.
    position        integer     NOT NULL CHECK (position >= 1),
    height          integer     NOT NULL DEFAULT 1 CHECK (height BETWEEN 1 AND 20),
    kind            text        NOT NULL DEFAULT 'OTHER'
                    CHECK (kind IN ('PATCH_PANEL', 'SWITCH', 'SERVER', 'STORAGE', 'PDU', 'UPS', 'CABLE_MANAGER',
                                    'SHELF', 'OTHER')),
    label           text        NOT NULL CHECK (length(trim(label)) > 0),
    item_id         uuid,
    serial_id       uuid,
    -- Typical draw in watts; heat out is taken as equal.
    power_watts     integer     NOT NULL DEFAULT 0 CHECK (power_watts >= 0),
    ports           integer     CHECK (ports >= 0),
    FOREIGN KEY (tenant_id, legal_entity_id, rack_id) REFERENCES build_racks (tenant_id, legal_entity_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, item_id) REFERENCES items (tenant_id, id),
    FOREIGN KEY (serial_id) REFERENCES serial_numbers (id)
);
CREATE INDEX build_rack_items_rack_idx ON build_rack_items (rack_id, position);

CREATE TABLE test_certificates (
    id                      uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id               uuid        NOT NULL,
    legal_entity_id         uuid        NOT NULL,
    project_id              uuid        NOT NULL,
    number                  text        NOT NULL,
    kind                    text        NOT NULL CHECK (kind IN ('CABLE_TEST', 'CALIBRATION', 'COMMISSIONING', 'OTHER')),
    title                   text        NOT NULL CHECK (length(trim(title)) > 0),
    -- What was tested or calibrated, e.g. "Weighbridge WB-2, 60 t" (for calibration).
    subject                 text,
    standard                text,
    instrument              text,
    instrument_serial       text,
    instrument_calibrated_until date,
    tested_on               date        NOT NULL,
    tested_by               text        NOT NULL,
    -- PASS or FAIL is worked out from the results; ISSUED locks the certificate.
    result                  text        NOT NULL DEFAULT 'PASS' CHECK (result IN ('PASS', 'FAIL')),
    status                  text        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'ISSUED')),
    notes                   text,
    issued_at               timestamptz,
    issued_by               uuid,
    created_at              timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id)
);

-- Port schedule: one row per cable link.
CREATE TABLE build_links (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid          NOT NULL,
    legal_entity_id uuid          NOT NULL,
    project_id      uuid          NOT NULL,
    label           text          NOT NULL CHECK (length(trim(label)) > 0),
    rack_id         uuid,
    panel           text,
    port            text,
    -- The far end: an outlet, another panel port or a device.
    to_location     text          NOT NULL,
    media           text          NOT NULL
                    CHECK (media IN ('CAT6', 'CAT6A', 'CAT7', 'OM3', 'OM4', 'OS2', 'COAX', 'OTHER')),
    length_m        numeric(8, 2) CHECK (length_m >= 0),
    status          text          NOT NULL DEFAULT 'PLANNED' CHECK (status IN ('PLANNED', 'INSTALLED', 'PASSED', 'FAILED')),
    certificate_id  uuid,
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, rack_id) REFERENCES build_racks (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, legal_entity_id, certificate_id) REFERENCES test_certificates (tenant_id, legal_entity_id, id),
    UNIQUE (project_id, label),
    UNIQUE (tenant_id, legal_entity_id, id)
);

CREATE TABLE test_results (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id       uuid           NOT NULL,
    legal_entity_id uuid           NOT NULL,
    certificate_id  uuid           NOT NULL,
    line_no         integer        NOT NULL,
    -- A cable link for cable tests; otherwise the point or parameter measured.
    link_id         uuid,
    point           text           NOT NULL,
    -- For calibration: the reference applied, and readings before and after adjustment.
    reference       numeric(18, 4),
    as_found        numeric(18, 4),
    as_left         numeric(18, 4),
    tolerance       numeric(18, 4),
    unit            text,
    -- For cable tests: length and worst-case margin (dB) as reported by the tester.
    length_m        numeric(8, 2),
    margin_db       numeric(7, 2),
    passed          boolean        NOT NULL,
    remark          text,
    FOREIGN KEY (tenant_id, legal_entity_id, certificate_id) REFERENCES test_certificates (tenant_id, legal_entity_id, id)
        ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, legal_entity_id, link_id) REFERENCES build_links (tenant_id, legal_entity_id, id),
    UNIQUE (certificate_id, line_no)
);

CREATE TABLE project_handovers (
    id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         uuid        NOT NULL,
    legal_entity_id   uuid        NOT NULL,
    project_id        uuid        NOT NULL,
    number            text        NOT NULL,
    handover_date     date        NOT NULL,
    scope             text        NOT NULL,
    -- Outstanding snags accepted at handover, one per line.
    snags             text,
    warranty_until    date,
    recipient_name    text,
    recipient_title   text,
    recipient_email   text,
    status            text        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'SIGNED')),
    -- The customer's signature drawn on screen, as a PNG.
    signature         bytea,
    signed_at         timestamptz,
    -- The staff member who presented it for signature.
    witnessed_by      uuid,
    created_by        uuid,
    created_at        timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, project_id) REFERENCES projects (tenant_id, legal_entity_id, id),
    UNIQUE (tenant_id, legal_entity_id, number),
    UNIQUE (tenant_id, legal_entity_id, id),
    CHECK (status = 'DRAFT' OR (signature IS NOT NULL AND signed_at IS NOT NULL AND recipient_name IS NOT NULL))
);

CREATE TABLE project_handover_certificates (
    handover_id     uuid NOT NULL,
    certificate_id  uuid NOT NULL,
    tenant_id       uuid NOT NULL,
    legal_entity_id uuid NOT NULL,
    PRIMARY KEY (handover_id, certificate_id),
    FOREIGN KEY (tenant_id, legal_entity_id, handover_id) REFERENCES project_handovers (tenant_id, legal_entity_id, id)
        ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, legal_entity_id, certificate_id) REFERENCES test_certificates (tenant_id, legal_entity_id, id)
);

-- A signed handover is a record and cannot change.
CREATE FUNCTION project_handover_freeze() RETURNS trigger
    LANGUAGE plpgsql
AS $$
BEGIN
    IF OLD.status = 'SIGNED' THEN
        RAISE EXCEPTION 'Handover % has been signed and cannot change', OLD.number USING ERRCODE = 'check_violation';
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER project_handover_freeze BEFORE UPDATE OR DELETE ON project_handovers
    FOR EACH ROW EXECUTE FUNCTION project_handover_freeze();

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['build_zones', 'build_racks', 'build_rack_items', 'build_links', 'test_certificates',
                             'test_results', 'project_handovers', 'project_handover_certificates'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE, DELETE ON build_zones, build_racks, build_rack_items, build_links, test_certificates,
    test_results, project_handovers, project_handover_certificates TO erp_app;
