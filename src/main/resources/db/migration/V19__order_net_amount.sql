-- Whop creator payout (amount_after_fees), distinct from the customer gross in amount.
-- Hibernate ddl-auto=update adds this in dev; run this where schema is managed manually.

ALTER TABLE relay_order ADD COLUMN IF NOT EXISTS net_amount NUMERIC(12, 2);
