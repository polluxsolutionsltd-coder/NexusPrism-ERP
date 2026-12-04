-- Departments and reporting lines for roles: each department has a head, and subordinate
-- roles report up to it. Administrators can rename roles, edit their job descriptions,
-- move them between departments and change who they report to. Existing organisations get
-- the built-in hierarchy and the new subordinate roles from the Java migration V29.

ALTER TABLE roles ADD COLUMN department text;
ALTER TABLE roles ADD COLUMN reports_to_role_id uuid;
-- No ON DELETE action: the app refuses to remove a role others still report to.
ALTER TABLE roles ADD CONSTRAINT roles_reports_to_fk FOREIGN KEY (tenant_id, reports_to_role_id)
    REFERENCES roles (tenant_id, id);
ALTER TABLE roles ADD CONSTRAINT roles_not_own_head CHECK (reports_to_role_id IS NULL OR reports_to_role_id <> id);
