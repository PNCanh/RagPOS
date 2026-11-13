-- Word section 5.2.4.1. Walk-in customers use a NULL Sales.customer_id.
CREATE TABLE customers (
    customer_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    full_name VARCHAR(150) NOT NULL CHECK (btrim(full_name) <> ''),
    phone VARCHAR(25),
    email VARCHAR(254),
    address TEXT,
    status VARCHAR(15) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','INACTIVE')),
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id,customer_id)
);
CREATE INDEX customers_phone_idx ON customers (tenant_id,phone);
-- Phone is intentionally not UNIQUE: the document leaves duplicate-phone policy open.
