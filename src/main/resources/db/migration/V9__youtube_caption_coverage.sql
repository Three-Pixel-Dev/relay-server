-- Explicit passage provenance and persisted YouTube caption/transcription coverage.
-- Existing rows intentionally remain NULL so legacy fallback data is never relabeled as verified captions.

ALTER TABLE relay_passage
    ADD COLUMN IF NOT EXISTS content_origin VARCHAR(32);

ALTER TABLE relay_source
    ADD COLUMN IF NOT EXISTS youtube_coverage_json JSONB;

ALTER TABLE relay_source_profile
    ADD COLUMN IF NOT EXISTS videos_checked_count INTEGER,
    ADD COLUMN IF NOT EXISTS videos_captioned_count INTEGER,
    ADD COLUMN IF NOT EXISTS videos_transcribed_count INTEGER;
