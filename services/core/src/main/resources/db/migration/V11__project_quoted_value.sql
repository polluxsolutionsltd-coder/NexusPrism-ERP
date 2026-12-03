-- The amount quoted to the customer for a project, entered by hand. It can differ from the
-- contract value agreed in the end, and from the total of the quotations linked to the project.
ALTER TABLE projects ADD COLUMN quoted_value numeric(18, 2) CHECK (quoted_value >= 0);
