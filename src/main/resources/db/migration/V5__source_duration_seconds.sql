-- Persist media/YouTube duration in seconds on relay_source so the thin-source mass gate
-- can count YouTube talk duration even without an uploaded audio/video file.
ALTER TABLE relay_source
    ADD COLUMN IF NOT EXISTS duration_seconds DOUBLE PRECISION;

