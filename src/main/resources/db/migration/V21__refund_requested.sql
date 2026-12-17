-- A Paddle refund stays requested until the adjustment is approved.
-- refunded_at is set only then. Requesting a refund must not set refunded_at.
-- Hibernate ddl-auto=update adds these on API startup. This script is the manual apply.

ALTER TABLE relay_subscription
	ADD COLUMN IF NOT EXISTS refund_requested_at timestamptz,
	ADD COLUMN IF NOT EXISTS refund_adjustment_id varchar(64);
