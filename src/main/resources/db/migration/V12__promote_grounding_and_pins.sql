-- Promote feature hardening: Higgsfield request/status tracking, grounded media references,
-- explicit error notes, and pin graphic captions.
-- Hibernate ddl-auto=update adds these in dev; run this where schema is managed manually.

ALTER TABLE relay_promo_asset ADD COLUMN IF NOT EXISTS provider_request_id VARCHAR(120);
ALTER TABLE relay_promo_asset ADD COLUMN IF NOT EXISTS provider_status VARCHAR(60);
ALTER TABLE relay_promo_asset ADD COLUMN IF NOT EXISTS error_message TEXT;
ALTER TABLE relay_promo_asset ADD COLUMN IF NOT EXISTS source_media_json TEXT;
ALTER TABLE relay_promo_asset ADD COLUMN IF NOT EXISTS caption TEXT;
