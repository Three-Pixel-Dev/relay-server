-- Persist real exported A4 PDF page count alongside US Letter page_count.
ALTER TABLE relay_product
    ADD COLUMN IF NOT EXISTS page_count_a4 INTEGER;
