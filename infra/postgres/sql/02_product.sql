-- Word sections 5.2.3.1-5.2.3.2. External UUIDs deliberately have no cross-database FK.
CREATE TABLE categories (
    category_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    category_name VARCHAR(150) NOT NULL CHECK (btrim(category_name) <> ''),
    status VARCHAR(15) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','INACTIVE')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id,category_name),
    UNIQUE (tenant_id,category_id)
);
CREATE TABLE products (
    product_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    category_id UUID,
    sku VARCHAR(60) NOT NULL CHECK (btrim(sku) <> ''),
    barcode VARCHAR(80) CHECK (barcode IS NULL OR btrim(barcode) <> ''),
    product_name VARCHAR(200) NOT NULL CHECK (btrim(product_name) <> ''),
    unit_code VARCHAR(30) NOT NULL CHECK (btrim(unit_code) <> ''),
    quantity_scale SMALLINT NOT NULL CHECK (quantity_scale BETWEEN 0 AND 3),
    selling_price NUMERIC(18,2) NOT NULL CHECK (selling_price >= 0),
    currency CHAR(3) NOT NULL DEFAULT 'VND',
    status VARCHAR(15) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','DISCONTINUED')),
    modified_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id,sku),
    UNIQUE (tenant_id,barcode),
    UNIQUE (tenant_id,product_id),
    FOREIGN KEY (tenant_id,category_id) REFERENCES categories(tenant_id,category_id) ON DELETE RESTRICT
);
CREATE INDEX products_search_idx ON products (tenant_id,status,product_name);
-- Product service normalizes SKU/barcode before writes and validates modified_by against Auth.
-- Price/unit changes never rewrite snapshots already held by Sales or Reporting.
