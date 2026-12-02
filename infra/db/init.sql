-- Bootstraps the two database roles used by NexusPrism ERP.
-- Run once as a PostgreSQL superuser (docker-compose and CI do this automatically).
--
--   erp_owner : owns the schema and runs Flyway migrations. Never used by the running app.
--   erp_app   : used by the running services. Not a superuser, no BYPASSRLS, so every
--               query is filtered by the row-level security policies.
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'erp_owner') THEN
    CREATE ROLE erp_owner LOGIN PASSWORD 'erp_owner' NOSUPERUSER NOBYPASSRLS;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'erp_app') THEN
    CREATE ROLE erp_app LOGIN PASSWORD 'erp_app' NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE;
  END IF;
END
$$;

SELECT 'CREATE DATABASE nexusprism OWNER erp_owner'
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'nexusprism')\gexec

\connect nexusprism
ALTER SCHEMA public OWNER TO erp_owner;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO erp_app;
