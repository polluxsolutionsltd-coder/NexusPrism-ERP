-- Selling to other firms, part 4: white-label branding.
--
-- A workspace can show its own name, colour and logo in the app and on its sign-in page,
-- reached by a link with its workspace address or by its own domain. Plans that allow it
-- (Enterprise to start) can also hide "Powered by NexusPrism".

ALTER TABLE plans ADD COLUMN white_label boolean NOT NULL DEFAULT false;
UPDATE plans SET white_label = true WHERE code = 'ENTERPRISE';

-- The workspace's own domain, e.g. erp.acme.co.ke. Set by the operator once the domain points here.
ALTER TABLE tenants ADD COLUMN custom_domain text UNIQUE CHECK (custom_domain ~ '^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$');

CREATE TABLE tenant_branding (
    tenant_id       uuid        PRIMARY KEY REFERENCES tenants (id),
    app_name        text        CHECK (length(trim(app_name)) BETWEEN 1 AND 40),
    primary_color   text        CHECK (primary_color ~ '^#[0-9a-f]{6}$'),
    logo            bytea,
    logo_type       text,
    logo_width      integer,
    logo_height     integer,
    hide_powered_by boolean     NOT NULL DEFAULT false,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CHECK ((logo IS NULL) = (logo_type IS NULL))
);
ALTER TABLE tenant_branding ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_branding FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_branding USING (tenant_id = app_current_tenant())
    WITH CHECK (tenant_id = app_current_tenant());
GRANT SELECT, INSERT, UPDATE, DELETE ON tenant_branding TO erp_app;

-- What the sign-in page shows before anyone signs in: the workspace named by its address, or
-- the one whose own domain the page was opened on. Active workspaces only.
CREATE FUNCTION public_branding(p_slug text, p_host text)
    RETURNS TABLE (slug text, name text, app_name text, primary_color text, has_logo boolean,
                   logo_updated_at timestamptz, hide_powered_by boolean)
    LANGUAGE plpgsql SECURITY DEFINER
    SET search_path = public, pg_temp
AS $$
#variable_conflict use_column
DECLARE
    t record;
BEGIN
    SELECT * INTO t FROM tenants
     WHERE status = 'ACTIVE'
       AND ((p_slug IS NOT NULL AND tenants.slug = lower(p_slug))
            OR (p_slug IS NULL AND p_host IS NOT NULL AND tenants.custom_domain = lower(p_host)));
    IF NOT FOUND THEN
        RETURN;
    END IF;
    PERFORM set_config('app.current_tenant_id', t.id::text, true);
    slug := t.slug;
    name := t.name;
    SELECT b.app_name, b.primary_color, b.logo IS NOT NULL, b.updated_at,
           b.hide_powered_by AND coalesce((SELECT p.white_label FROM plans p WHERE p.code = t.plan_code), false)
      INTO app_name, primary_color, has_logo, logo_updated_at, hide_powered_by
      FROM tenant_branding b WHERE b.tenant_id = t.id;
    has_logo := coalesce(has_logo, false);
    hide_powered_by := coalesce(hide_powered_by, false);
    PERFORM set_config('app.current_tenant_id', '', true);
    RETURN NEXT;
END
$$;
REVOKE ALL ON FUNCTION public_branding(text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public_branding(text, text) TO erp_app;

CREATE FUNCTION public_branding_logo(p_slug text)
    RETURNS TABLE (logo bytea, logo_type text)
    LANGUAGE plpgsql SECURITY DEFINER
    SET search_path = public, pg_temp
AS $$
#variable_conflict use_column
DECLARE
    v_id uuid;
BEGIN
    SELECT id INTO v_id FROM tenants WHERE tenants.slug = lower(p_slug) AND status = 'ACTIVE';
    IF v_id IS NULL THEN
        RETURN;
    END IF;
    PERFORM set_config('app.current_tenant_id', v_id::text, true);
    RETURN QUERY SELECT b.logo, b.logo_type FROM tenant_branding b WHERE b.tenant_id = v_id AND b.logo IS NOT NULL;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;
REVOKE ALL ON FUNCTION public_branding_logo(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public_branding_logo(text) TO erp_app;

-- The operator sets a workspace's own domain.
CREATE FUNCTION platform_set_tenant_domain(p_id uuid, p_domain text) RETURNS boolean
    LANGUAGE sql SECURITY DEFINER
    SET search_path = public, pg_temp
AS $$
    UPDATE tenants SET custom_domain = nullif(lower(trim(p_domain)), '') WHERE id = p_id RETURNING true
$$;
REVOKE ALL ON FUNCTION platform_set_tenant_domain(uuid, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform_set_tenant_domain(uuid, text) TO erp_app;

-- The operator's list now shows each workspace's own domain.
DROP FUNCTION platform_tenant_summaries();
CREATE FUNCTION platform_tenant_summaries()
    RETURNS TABLE (id uuid, slug text, name text, country_code text, base_currency text, status text,
                   signup_source text, contact_email text, trial_ends_at timestamptz, created_at timestamptz,
                   users bigint, companies bigint, last_sign_in timestamptz,
                   plan_code text, billing_cycle text, subscription_status text, paid_until date,
                   custom_domain text)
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
        custom_domain := t.custom_domain;
        SELECT count(*), max(u.last_login_at) INTO users, last_sign_in FROM users u WHERE u.tenant_id = t.id;
        SELECT count(*) INTO companies FROM legal_entities e WHERE e.tenant_id = t.id;
        RETURN NEXT;
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;
REVOKE ALL ON FUNCTION platform_tenant_summaries() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform_tenant_summaries() TO erp_app;
