-- A business line for hardware sold on its own or as extra purchases in a project: servers,
-- weighing scales, custom laptops and tablets, electronic cargo tracking seals, warehouse
-- management equipment and the like.

CREATE OR REPLACE FUNCTION seed_default_business_lines(p_tenant uuid) RETURNS void
    LANGUAGE sql
AS $$
    INSERT INTO business_lines (tenant_id, code, name)
    VALUES (p_tenant, 'CABLING', 'Structured cabling'),
           (p_tenant, 'DATACENTRE', 'Data centre'),
           (p_tenant, 'WEIGHING', 'Weighing systems'),
           (p_tenant, 'SOFTWARE', 'Software development'),
           (p_tenant, 'SUPPORT', 'Support and maintenance'),
           (p_tenant, 'HARDWARE', 'Hardware and equipment supply'),
           (p_tenant, 'ADMIN', 'Administration')
    ON CONFLICT DO NOTHING
$$;

DO $$
DECLARE
    t record;
BEGIN
    FOR t IN SELECT id FROM tenants LOOP
        PERFORM set_config('app.current_tenant_id', t.id::text, true);
        PERFORM seed_default_business_lines(t.id);
    END LOOP;
    PERFORM set_config('app.current_tenant_id', '', true);
END
$$;
