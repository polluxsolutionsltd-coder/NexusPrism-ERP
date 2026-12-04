-- Selling to other firms, part 2: plans and billing.
--
-- The platform sells NexusPrism on plans (a price per month or per year, and how many people
-- and companies a workspace may have). A workspace picks a plan, gets a subscription invoice,
-- pays by bank transfer or M-Pesa quoting the invoice number, and the operator confirms the
-- payment. When a trial ends, or a paid period ends and the grace days pass, the workspace
-- turns read-only until it pays.

CREATE TABLE plans (
    code          text          PRIMARY KEY CHECK (code ~ '^[A-Z][A-Z0-9_]{1,30}$'),
    name          text          NOT NULL,
    description   text          NOT NULL DEFAULT '',
    currency      char(3)       NOT NULL,
    monthly_price numeric(14,2) NOT NULL CHECK (monthly_price >= 0),
    annual_price  numeric(14,2) NOT NULL CHECK (annual_price >= 0),
    max_users     integer       CHECK (max_users > 0),
    max_companies integer       CHECK (max_companies > 0),
    active        boolean       NOT NULL DEFAULT true,
    sort_order    integer       NOT NULL DEFAULT 0,
    created_at    timestamptz   NOT NULL DEFAULT now()
);
-- The catalogue is the same for every workspace; only the operator endpoints change it.
GRANT SELECT, INSERT, UPDATE ON plans TO erp_app;

-- Starting prices; the operator changes them from the operator console.
INSERT INTO plans (code, name, description, currency, monthly_price, annual_price, max_users, max_companies, sort_order) VALUES
    ('STARTER', 'Starter', 'One company and a small team', 'KES', 7500, 75000, 5, 1, 1),
    ('BUSINESS', 'Business', 'A growing firm with a few companies', 'KES', 20000, 200000, 20, 3, 2),
    ('ENTERPRISE', 'Enterprise', 'A group with no limits on people or companies', 'KES', 50000, 500000, NULL, NULL, 3);

-- COMPLIMENTARY: set up by the operator, never billed (Pollux's own group).
-- TRIAL: free until trial_ends_at. ACTIVE: paid until paid_until. CANCELLED: read-only.
ALTER TABLE tenants
    ADD COLUMN plan_code           text REFERENCES plans (code),
    ADD COLUMN billing_cycle       text NOT NULL DEFAULT 'MONTHLY' CHECK (billing_cycle IN ('MONTHLY', 'ANNUAL')),
    ADD COLUMN subscription_status text NOT NULL DEFAULT 'COMPLIMENTARY'
        CHECK (subscription_status IN ('COMPLIMENTARY', 'TRIAL', 'ACTIVE', 'CANCELLED')),
    ADD COLUMN paid_until          date;

UPDATE tenants SET plan_code = 'BUSINESS', subscription_status = 'TRIAL' WHERE signup_source = 'SELF';
UPDATE tenants SET plan_code = 'ENTERPRISE' WHERE signup_source = 'PLATFORM';
ALTER TABLE tenants ALTER COLUMN plan_code SET NOT NULL;
ALTER TABLE tenants ALTER COLUMN plan_code SET DEFAULT 'ENTERPRISE';

CREATE SEQUENCE subscription_invoice_number;
GRANT USAGE ON SEQUENCE subscription_invoice_number TO erp_app;

CREATE TABLE subscription_invoices (
    id                uuid          PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         uuid          NOT NULL REFERENCES tenants (id),
    number            text          NOT NULL UNIQUE,
    plan_code         text          NOT NULL REFERENCES plans (code),
    billing_cycle     text          NOT NULL CHECK (billing_cycle IN ('MONTHLY', 'ANNUAL')),
    period_start      date          NOT NULL,
    period_end        date          NOT NULL CHECK (period_end >= period_start),
    amount            numeric(14,2) NOT NULL CHECK (amount >= 0),
    currency          char(3)       NOT NULL,
    status            text          NOT NULL DEFAULT 'ISSUED' CHECK (status IN ('ISSUED', 'PAID', 'VOID')),
    issued_at         timestamptz   NOT NULL DEFAULT now(),
    due_date          date          NOT NULL,
    requested_by      uuid          REFERENCES users (id),
    paid_at           timestamptz,
    payment_method    text,
    payment_reference text,
    CHECK (status <> 'PAID' OR paid_at IS NOT NULL)
);
CREATE INDEX subscription_invoices_tenant ON subscription_invoices (tenant_id, issued_at DESC);
-- One invoice waiting for payment at a time.
CREATE UNIQUE INDEX subscription_invoices_one_open ON subscription_invoices (tenant_id) WHERE status = 'ISSUED';

ALTER TABLE subscription_invoices ENABLE ROW LEVEL SECURITY;
ALTER TABLE subscription_invoices FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON subscription_invoices USING (tenant_id = app_current_tenant())
    WITH CHECK (tenant_id = app_current_tenant());
GRANT SELECT, INSERT, UPDATE ON subscription_invoices TO erp_app;

SELECT migration_grant_role_permissions('ADMIN', ARRAY['billing.manage']);

-- The operator's list now shows each workspace's plan and subscription.
DROP FUNCTION platform_tenant_summaries();
CREATE FUNCTION platform_tenant_summaries()
    RETURNS TABLE (id uuid, slug text, name text, country_code text, base_currency text, status text,
                   signup_source text, contact_email text, trial_ends_at timestamptz, created_at timestamptz,
                   users bigint, companies bigint, last_sign_in timestamptz,
                   plan_code text, billing_cycle text, subscription_status text, paid_until date)
    LANGUAGE plpgsql SECURITY DEFINER
    SET search_path = public, pg_temp
AS $$
#variable_conflict use_column
DECLARE
    t record;
BEGIN
    FOR t IN SELECT * FROM tenants ORDER BY created_at DESC LOOP
        PERFORM set_config('app.current_tenant_id', t.id::text, true);
        id := t.id;
        slug := t.slug;
        name := t.name;
        country_code := t.country_code;
        base_currency := t.base_currency;
        status := t.status;
        signup_source := t.signup_source;
        contact_email := t.contact_email;
        trial_ends_at := t.trial_ends_at;
        created_at := t.created_at;
        plan_code := t.plan_code;
        billing_cycle := t.billing_cycle;
        subscription_status := t.subscription_status;
        paid_until := t.paid_until;
        SELECT count(*), max(u.last_login_at) INTO users, last_sign_in FROM users u WHERE u.tenant_id = t.id;
        SELECT count(*) INTO companies FROM legal_entities e WHERE e.tenant_id = t.id;
        RETURN NEXT;
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;
REVOKE ALL ON FUNCTION platform_tenant_summaries() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform_tenant_summaries() TO erp_app;
