-- Whop listing draft persistence, affiliate verification state, and incomplete-setup tracking.
-- Hibernate ddl-auto=update adds these in dev; run this where schema is managed manually.

ALTER TABLE relay_listing ADD COLUMN IF NOT EXISTS headline VARCHAR(120);
ALTER TABLE relay_listing ADD COLUMN IF NOT EXISTS affiliate_rate NUMERIC(5, 2);
ALTER TABLE relay_listing ADD COLUMN IF NOT EXISTS affiliate_verified BOOLEAN;
ALTER TABLE relay_listing ADD COLUMN IF NOT EXISTS gallery_summary_json TEXT;

ALTER TABLE relay_whop_product ADD COLUMN IF NOT EXISTS affiliate_verified BOOLEAN;
ALTER TABLE relay_whop_product ADD COLUMN IF NOT EXISTS last_publish_error TEXT;
ALTER TABLE relay_whop_product ADD COLUMN IF NOT EXISTS publish_locked_until TIMESTAMPTZ;
