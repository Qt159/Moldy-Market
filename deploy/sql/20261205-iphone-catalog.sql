BEGIN;

SET LOCAL lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS catalog_variants (
    variant_key varchar(120) PRIMARY KEY,
    category_id uuid NOT NULL REFERENCES categories(id),
    brand varchar(60) NOT NULL,
    model varchar(100) NOT NULL,
    storage varchar(20) NOT NULL,
    UNIQUE (category_id, brand, model, storage),
    UNIQUE (category_id, variant_key)
);

CREATE TABLE IF NOT EXISTS catalog_price_observations (
    source varchar(40) NOT NULL,
    source_listing_id varchar(100) NOT NULL,
    observed_at timestamptz NOT NULL,
    variant_key varchar(120) NOT NULL REFERENCES catalog_variants(variant_key),
    condition varchar(20) NOT NULL CHECK (condition IN ('NEW', 'USED')),
    price_kind varchar(30) NOT NULL CHECK (price_kind IN ('MARKETPLACE_ASK', 'RETAIL')),
    price_vnd bigint NOT NULL CHECK (price_vnd > 0),
    source_url text NOT NULL,
    PRIMARY KEY (source, source_listing_id, observed_at)
);

CREATE INDEX IF NOT EXISTS catalog_price_recent_idx
    ON catalog_price_observations (source, observed_at DESC);

ALTER TABLE products
    ADD COLUMN IF NOT EXISTS catalog_variant_key varchar(120),
    DROP CONSTRAINT IF EXISTS fk_products_catalog_variant_category;
ALTER TABLE products ADD CONSTRAINT fk_products_catalog_variant_category
    FOREIGN KEY (category_id, catalog_variant_key)
    REFERENCES catalog_variants (category_id, variant_key);

COMMIT;
