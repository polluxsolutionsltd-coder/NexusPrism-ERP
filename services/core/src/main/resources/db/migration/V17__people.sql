-- Phase 3a: people.
--
-- Employee records build on the staff table from project delivery: everyone who books time
-- is already there, and HR adds personal, statutory and employment details. Pay is kept apart
-- (with payroll, in a later migration) so that HR access never shows salaries.
--
-- Leave follows the Employment Act: 21 working days of annual leave a year, sick leave,
-- 90 days' maternity and 14 days' paternity leave. Leave is counted in working days
-- (weekends and public holidays left out) or calendar days, by leave type. Each type has a
-- yearly entitlement; annual leave is pro-rated in the year someone joins and can carry a
-- set number of days into the next year. Adjustments record opening balances and
-- corrections.
--
-- Certifications (electrical licence, working at heights, first aid, Fluke CCTT, NCA,
-- vendor certifications...) are kept with their expiry dates, so the ones running out can be
-- listed before people are sent to site with a lapsed card.

ALTER TABLE staff
    ADD COLUMN employment_type   text NOT NULL DEFAULT 'PERMANENT'
        CHECK (employment_type IN ('PERMANENT', 'CONTRACT', 'CASUAL', 'INTERN', 'CONSULTANT')),
    ADD COLUMN department        text,
    ADD COLUMN national_id       text,
    ADD COLUMN kra_pin           text CHECK (kra_pin ~ '^[AP][0-9]{9}[A-Z]$'),
    ADD COLUMN nssf_number       text,
    ADD COLUMN shif_number       text,
    ADD COLUMN date_of_birth     date,
    ADD COLUMN gender            text CHECK (gender IN ('FEMALE', 'MALE')),
    ADD COLUMN phone             text,
    ADD COLUMN email             text,
    ADD COLUMN address           text,
    ADD COLUMN next_of_kin       text,
    ADD COLUMN next_of_kin_phone text,
    ADD COLUMN hire_date         date,
    ADD COLUMN end_date          date,
    ADD COLUMN end_reason        text,
    ADD COLUMN manager_id        uuid,
    ADD CONSTRAINT staff_dates_check CHECK (end_date IS NULL OR hire_date IS NULL OR end_date >= hire_date),
    ADD CONSTRAINT staff_manager_fk FOREIGN KEY (tenant_id, legal_entity_id, manager_id)
        REFERENCES staff (tenant_id, legal_entity_id, id);
CREATE UNIQUE INDEX staff_kra_pin_idx ON staff (tenant_id, legal_entity_id, kra_pin) WHERE kra_pin IS NOT NULL;
CREATE UNIQUE INDEX staff_national_id_idx ON staff (tenant_id, legal_entity_id, national_id) WHERE national_id IS NOT NULL;

-- ---------------------------------------------------------------------------
-- Public holidays: left out when leave is counted in working days.
-- ---------------------------------------------------------------------------
CREATE TABLE public_holidays (
    tenant_id    uuid NOT NULL REFERENCES tenants (id),
    holiday_date date NOT NULL,
    name         text NOT NULL CHECK (length(trim(name)) > 0),
    PRIMARY KEY (tenant_id, holiday_date)
);

-- ---------------------------------------------------------------------------
-- Leave types, shared by the group.
-- ---------------------------------------------------------------------------
CREATE TABLE leave_types (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        uuid          NOT NULL REFERENCES tenants (id),
    code             text          NOT NULL CHECK (code ~ '^[A-Z][A-Z0-9_]{1,19}$'),
    name             text          NOT NULL CHECK (length(trim(name)) > 0),
    -- Days a year someone is entitled to; empty means no fixed entitlement (e.g. unpaid).
    days_per_year    numeric(6, 1) CHECK (days_per_year >= 0),
    -- WORKING days leave out weekends and public holidays; CALENDAR days count every day.
    counts           text          NOT NULL DEFAULT 'WORKING' CHECK (counts IN ('WORKING', 'CALENDAR')),
    is_paid          boolean       NOT NULL DEFAULT true,
    -- Pro-rate the entitlement in the year someone joins.
    pro_rata         boolean       NOT NULL DEFAULT false,
    -- Unused days that may be carried into the next year.
    carry_forward    numeric(6, 1) NOT NULL DEFAULT 0 CHECK (carry_forward >= 0),
    -- Only for employees of this gender (maternity, paternity).
    gender           text          CHECK (gender IN ('FEMALE', 'MALE')),
    is_active        boolean       NOT NULL DEFAULT true,
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, id)
);

CREATE FUNCTION seed_leave_types(p_tenant uuid) RETURNS void
    LANGUAGE sql
AS $$
    INSERT INTO leave_types (tenant_id, code, name, days_per_year, counts, is_paid, pro_rata, carry_forward, gender)
    VALUES (p_tenant, 'ANNUAL',        'Annual leave',        21,   'WORKING',  true,  true,  5, NULL),
           (p_tenant, 'SICK',          'Sick leave',          14,   'WORKING',  true,  false, 0, NULL),
           (p_tenant, 'MATERNITY',     'Maternity leave',     90,   'CALENDAR', true,  false, 0, 'FEMALE'),
           (p_tenant, 'PATERNITY',     'Paternity leave',     14,   'CALENDAR', true,  false, 0, 'MALE'),
           (p_tenant, 'COMPASSIONATE', 'Compassionate leave', 5,    'WORKING',  true,  false, 0, NULL),
           (p_tenant, 'STUDY',         'Study and exam leave', 5,   'WORKING',  true,  false, 0, NULL),
           (p_tenant, 'UNPAID',        'Unpaid leave',        NULL, 'WORKING',  false, false, 0, NULL)
    ON CONFLICT DO NOTHING
$$;
REVOKE ALL ON FUNCTION seed_leave_types(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION seed_leave_types(uuid) TO erp_app;

-- ---------------------------------------------------------------------------
-- Leave requests and balance adjustments
-- ---------------------------------------------------------------------------
CREATE TABLE leave_requests (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid          NOT NULL,
    legal_entity_id uuid          NOT NULL,
    staff_id        uuid          NOT NULL,
    leave_type_id   uuid          NOT NULL,
    start_date      date          NOT NULL,
    end_date        date          NOT NULL,
    -- Worked out when requested, from the type's counting rule and the holidays then known.
    days            numeric(6, 1) NOT NULL CHECK (days > 0),
    reason          text,
    -- Who covers the work while away.
    cover           text,
    status          text          NOT NULL DEFAULT 'SUBMITTED'
                    CHECK (status IN ('SUBMITTED', 'APPROVED', 'REJECTED', 'CANCELLED')),
    decision_note   text,
    requested_by    uuid,
    requested_at    timestamptz   NOT NULL DEFAULT now(),
    decided_by      uuid,
    decided_at      timestamptz,
    CHECK (end_date >= start_date),
    -- A request stays within one leave year, so balances are per year.
    CHECK (extract(year FROM start_date) = extract(year FROM end_date)),
    FOREIGN KEY (tenant_id, legal_entity_id, staff_id) REFERENCES staff (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, leave_type_id) REFERENCES leave_types (tenant_id, id)
);
CREATE INDEX leave_requests_staff_idx ON leave_requests (staff_id, start_date);
CREATE INDEX leave_requests_dates_idx ON leave_requests (legal_entity_id, start_date, end_date);

CREATE TABLE leave_adjustments (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid          NOT NULL,
    legal_entity_id uuid          NOT NULL,
    staff_id        uuid          NOT NULL,
    leave_type_id   uuid          NOT NULL,
    leave_year      integer       NOT NULL CHECK (leave_year BETWEEN 2000 AND 2100),
    -- Positive adds days (an opening balance), negative takes them away.
    days            numeric(6, 1) NOT NULL CHECK (days <> 0),
    reason          text          NOT NULL CHECK (length(trim(reason)) > 0),
    created_by      uuid,
    created_at      timestamptz   NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, legal_entity_id, staff_id) REFERENCES staff (tenant_id, legal_entity_id, id),
    FOREIGN KEY (tenant_id, leave_type_id) REFERENCES leave_types (tenant_id, id)
);
CREATE INDEX leave_adjustments_staff_idx ON leave_adjustments (staff_id, leave_year);

-- ---------------------------------------------------------------------------
-- Certifications
-- ---------------------------------------------------------------------------
CREATE TABLE staff_certifications (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       uuid        NOT NULL,
    legal_entity_id uuid        NOT NULL,
    staff_id        uuid        NOT NULL,
    name            text        NOT NULL CHECK (length(trim(name)) > 0),
    issuer          text,
    number          text,
    issued_on       date,
    expires_on      date,
    notes           text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    CHECK (expires_on IS NULL OR issued_on IS NULL OR expires_on >= issued_on),
    FOREIGN KEY (tenant_id, legal_entity_id, staff_id) REFERENCES staff (tenant_id, legal_entity_id, id)
);
CREATE INDEX staff_certifications_staff_idx ON staff_certifications (staff_id);
CREATE INDEX staff_certifications_expiry_idx ON staff_certifications (legal_entity_id, expires_on);

-- Employee files (contract, ID copy, certificates) go with the other attachments.
ALTER TABLE attachments DROP CONSTRAINT attachments_record_type_check;
ALTER TABLE attachments ADD CONSTRAINT attachments_record_type_check CHECK (record_type IN ('PROJECT', 'TENDER',
    'CUSTOMER', 'SUPPLIER', 'QUOTATION', 'INVOICE', 'PURCHASE_ORDER', 'BILL', 'EMPLOYEE'));

-- ---------------------------------------------------------------------------
-- Row-level security, grants, permissions and defaults for existing tenants
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['public_holidays', 'leave_types', 'leave_requests', 'leave_adjustments',
                             'staff_certifications'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I USING (tenant_id = app_current_tenant()) '
            'WITH CHECK (tenant_id = app_current_tenant())', t);
    END LOOP;
END
$$;

GRANT SELECT, INSERT, UPDATE ON leave_types, leave_requests TO erp_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON public_holidays, leave_adjustments, staff_certifications TO erp_app;

DO $$
DECLARE
    t record;
BEGIN
    FOR t IN SELECT id FROM tenants LOOP
        PERFORM set_config('app.current_tenant_id', t.id::text, true);
        PERFORM seed_leave_types(t.id);
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['hr.read', 'hr.manage', 'leave.approve']);
