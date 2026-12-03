-- Persist verified Instagram post-page caption count per source (excluding search snippets and profile bio).
-- Existing rows intentionally remain NULL so legacy sources are marked unknown rather than invented.

ALTER TABLE relay_source
    ADD COLUMN IF NOT EXISTS instagram_post_captions_count INTEGER;
