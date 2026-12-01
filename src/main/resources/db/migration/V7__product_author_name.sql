-- Persist real author/byline name on relay_product (seeded from client_name or user.name on create,
-- editable on Branding, used in manuscript prompts, cover prompts, and PDF/DOCX/EPUB export).
ALTER TABLE relay_product
    ADD COLUMN IF NOT EXISTS author_name VARCHAR(255);

