-- Persist real exported PDF page count and structured last-step error for Retry UI.
ALTER TABLE relay_product
    ADD COLUMN IF NOT EXISTS page_count INTEGER,
    ADD COLUMN IF NOT EXISTS last_error_code VARCHAR(64),
    ADD COLUMN IF NOT EXISTS last_error_message TEXT;

