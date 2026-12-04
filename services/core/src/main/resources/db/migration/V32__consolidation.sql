-- Phase 5, part 4: group consolidation.
--
-- The group's companies are added together account by account, intercompany balances and
-- trading are eliminated, and companies keeping their books in another currency are
-- translated into the group's currency: assets and liabilities at the closing rate, income
-- and expenses at the average rate for the period (IAS 21). These are the rates.

CREATE TABLE consolidation_rates (
    tenant_id    uuid           NOT NULL,
    -- The company's currency; one unit of it is worth the rate in the group's currency.
    currency     char(3)        NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    period_end   date           NOT NULL,
    closing_rate numeric(18, 8) NOT NULL CHECK (closing_rate > 0),
    average_rate numeric(18, 8) NOT NULL CHECK (average_rate > 0),
    updated_by   uuid,
    updated_at   timestamptz    NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, currency, period_end)
);

ALTER TABLE consolidation_rates ENABLE ROW LEVEL SECURITY;
ALTER TABLE consolidation_rates FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON consolidation_rates USING (tenant_id = app_current_tenant())
    WITH CHECK (tenant_id = app_current_tenant());

GRANT SELECT, INSERT, UPDATE, DELETE ON consolidation_rates TO erp_app;
