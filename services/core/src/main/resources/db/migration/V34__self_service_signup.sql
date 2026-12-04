-- Selling to other firms, part 1: self-service sign-up.
--
-- A firm can create its own workspace (tenant) from the sign-in page when sign-up is switched
-- on (NEXUSPRISM_SIGNUP_ENABLED). It starts with a 30-day trial. The platform operator sees
-- every workspace, where it came from, and can suspend or reactivate it.

ALTER TABLE tenants
    ADD COLUMN signup_source text NOT NULL DEFAULT 'PLATFORM' CHECK (signup_source IN ('PLATFORM', 'SELF')),
    ADD COLUMN contact_email text,
    ADD COLUMN trial_ends_at timestamptz;

-- Whether a workspace address is in use, by any workspace (sign-up runs before any tenant is set).
CREATE FUNCTION tenant_slug_taken(p_slug text) RETURNS boolean
    LANGUAGE sql STABLE SECURITY DEFINER
    SET search_path = public, pg_temp
AS $$
    SELECT EXISTS (SELECT 1 FROM tenants WHERE slug = lower(p_slug))
$$;
REVOKE ALL ON FUNCTION tenant_slug_taken(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION tenant_slug_taken(text) TO erp_app;

-- Every workspace for the platform operator, with how many people and companies it has.
CREATE FUNCTION platform_tenant_summaries()
    RETURNS TABLE (id uuid, slug text, name text, country_code text, base_currency text, status text,
                   signup_source text, contact_email text, trial_ends_at timestamptz, created_at timestamptz,
                   users bigint, companies bigint, last_sign_in timestamptz)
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
        SELECT count(*), max(u.last_login_at) INTO users, last_sign_in FROM users u WHERE u.tenant_id = t.id;
        SELECT count(*) INTO companies FROM legal_entities e WHERE e.tenant_id = t.id;
        RETURN NEXT;
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;
REVOKE ALL ON FUNCTION platform_tenant_summaries() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform_tenant_summaries() TO erp_app;

-- Suspends or reactivates a workspace. A suspended workspace cannot sign in.
CREATE FUNCTION platform_set_tenant_status(p_id uuid, p_status text) RETURNS boolean
    LANGUAGE sql SECURITY DEFINER
    SET search_path = public, pg_temp
AS $$
    UPDATE tenants SET status = p_status WHERE id = p_id AND p_status IN ('ACTIVE', 'SUSPENDED') RETURNING true
$$;
REVOKE ALL ON FUNCTION platform_set_tenant_status(uuid, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform_set_tenant_status(uuid, text) TO erp_app;
