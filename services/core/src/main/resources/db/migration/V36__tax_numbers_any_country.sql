-- Customers' and suppliers' tax numbers may be from any country (a Ugandan TIN, a Tanzanian
-- TIN), not only a Kenyan KRA PIN. Firms outside Kenya now sign up and import their customers.
DO $$
DECLARE
    c record;
BEGIN
    FOR c IN SELECT conrelid::regclass AS tbl, conname FROM pg_constraint
             WHERE conrelid IN ('customers'::regclass, 'suppliers'::regclass) AND contype = 'c'
               AND pg_get_constraintdef(oid) LIKE '%kra_pin%'
    LOOP
        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', c.tbl, c.conname);
    END LOOP;
END
$$;
ALTER TABLE customers ADD CONSTRAINT customers_tax_number CHECK (kra_pin IS NULL OR kra_pin ~ '^[A-Z0-9/-]{4,30}$');
ALTER TABLE suppliers ADD CONSTRAINT suppliers_tax_number CHECK (kra_pin IS NULL OR kra_pin ~ '^[A-Z0-9/-]{4,30}$');
