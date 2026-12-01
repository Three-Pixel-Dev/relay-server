-- Persist how many Instagram public posts were read so the summary and step card display "N posts".
ALTER TABLE relay_source_profile
    ADD COLUMN IF NOT EXISTS posts_count INTEGER;

