-- Test-only copy of migrations/sales_db/002_discount_policies.sql (psql meta-commands stripped).
CREATE TABLE discount_policies (
    tenant_id UUID PRIMARY KEY,
    max_percent NUMERIC(5,2) NOT NULL DEFAULT 0 CHECK (max_percent >= 0 AND max_percent <= 100),
    max_amount NUMERIC(18,2) CHECK (max_amount IS NULL OR max_amount >= 0),
    updated_by UUID NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
