ALTER TABLE relay_outreach_template
    ADD COLUMN IF NOT EXISTS postal_address VARCHAR(500);
