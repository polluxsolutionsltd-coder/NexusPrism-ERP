#!/usr/bin/env bash
# Runs once, when the database volume is first created: the schema owner role and the database.
# The app's own restricted role (erp_app) is made by the app container when it starts.
set -euo pipefail
psql -v ON_ERROR_STOP=1 -U postgres -v pw="$DB_OWNER_PASSWORD" <<'SQL'
-- CREATEROLE lets the app container make its own restricted role, erp_app, as hosted
-- databases (Render, Neon) allow their owner role to.
SELECT 'CREATE ROLE erp_owner LOGIN CREATEROLE NOSUPERUSER NOBYPASSRLS'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'erp_owner')\gexec
ALTER ROLE erp_owner PASSWORD :'pw';
SELECT 'CREATE DATABASE nexusprism OWNER erp_owner'
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'nexusprism')\gexec
\connect nexusprism
ALTER SCHEMA public OWNER TO erp_owner;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
SQL
