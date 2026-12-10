alter table relay_user
	add column if not exists blocked boolean not null default false;

alter table relay_subscription
	add column if not exists amount_usd numeric(12, 2),
	add column if not exists payment_provider varchar(20),
	add column if not exists payment_reference varchar(255),
	add column if not exists refunded_at timestamptz;

update relay_subscription
set payment_reference = stripe_subscription_id
where payment_reference is null
  and stripe_subscription_id is not null;

update relay_subscription
set payment_provider = case
	when stripe_subscription_id like 'txn_%' then 'PADDLE'
	when stripe_subscription_id like 'cs_%' or stripe_subscription_id like 'sub_%' then 'STRIPE'
	else payment_provider
end
where payment_provider is null
  and stripe_subscription_id is not null;
