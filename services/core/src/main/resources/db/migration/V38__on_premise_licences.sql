-- On-premise installations: the signed licence installed here, and (on Pollux's own hosted
-- service) a register of the licences Pollux has issued to customers.
--
-- Neither table holds a workspace's data, so neither has row-level security. The app reaches both
-- only through the platform operator's endpoints, which need the platform admin key.

CREATE TABLE installation_licence (
    id           smallint PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    licence      text        NOT NULL,
    installed_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE issued_licences (
    id             uuid PRIMARY KEY,
    customer       text        NOT NULL,
    plan           text        NOT NULL,
    max_users      integer,
    max_companies  integer,
    max_workspaces integer     NOT NULL,
    white_label    boolean     NOT NULL,
    issued_on      date        NOT NULL,
    expires_on     date        NOT NULL,
    grace_days     integer     NOT NULL,
    support_until  date,
    notes          text        NOT NULL DEFAULT '',
    licence        text        NOT NULL,
    created_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX issued_licences_customer ON issued_licences (lower(customer), expires_on DESC);

GRANT SELECT, INSERT, UPDATE ON installation_licence TO erp_app;
GRANT SELECT, INSERT ON issued_licences TO erp_app;

-- On-premise, the installation's licence (not the workspace's hosted plan) decides whether
-- "Powered by NexusPrism ERP" may be hidden, so the sign-in page needs the workspace's own wish.
CREATE FUNCTION public_branding_hide_wanted(p_slug text)
    RETURNS TABLE (hide_powered_by boolean)
    LANGUAGE plpgsql SECURITY DEFINER
    SET search_path = public, pg_temp
AS $$
#variable_conflict use_column
DECLARE
    v_id uuid;
BEGIN
    SELECT id INTO v_id FROM tenants WHERE tenants.slug = lower(p_slug) AND status = 'ACTIVE';
    IF NOT FOUND THEN
        RETURN;
    END IF;
    PERFORM set_config('app.current_tenant_id', v_id::text, true);
    SELECT b.hide_powered_by INTO hide_powered_by FROM tenant_branding b WHERE b.tenant_id = v_id;
    hide_powered_by := coalesce(hide_powered_by, false);
    PERFORM set_config('app.current_tenant_id', '', true);
    RETURN NEXT;
END
$$;
REVOKE ALL ON FUNCTION public_branding_hide_wanted(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public_branding_hide_wanted(text) TO erp_app;
