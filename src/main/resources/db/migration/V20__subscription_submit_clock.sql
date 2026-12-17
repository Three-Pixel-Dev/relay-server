-- Facts from the browser at the moment the user activates a plan.
-- current_period_start / current_period_end stay the UTC instants that define the period.
-- submitted_timezone is the IANA zone (for example Asia/Yangon).
-- submitted_local_at is the wall-clock ISO-8601 datetime with its numeric offset
-- (for example 2026-12-18T00:15:30.123+06:30). Text, not timestamptz: the JDBC
-- session zone is UTC and must not shift this wall clock into UTC.
-- Hibernate ddl-auto=update adds the same columns on API startup. This script is
-- the manual apply. It does not drop or alter existing columns.

ALTER TABLE relay_subscription
	ADD COLUMN IF NOT EXISTS submitted_timezone varchar(64),
	ADD COLUMN IF NOT EXISTS submitted_local_at varchar(40);
