-- Persist user-selected reach platforms (e.g. "youtube,tiktok") per scheduled promo Short.
ALTER TABLE relay_promo_asset
    ADD COLUMN IF NOT EXISTS schedule_platforms VARCHAR(100);
