ALTER TABLE relay_whop_product
    ADD COLUMN IF NOT EXISTS product_route VARCHAR(255);
