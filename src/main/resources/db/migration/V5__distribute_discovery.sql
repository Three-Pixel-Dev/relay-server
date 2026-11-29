-- Weekly Relay discovery features + composed digest for storefront / newsletter blast.

CREATE TABLE IF NOT EXISTS relay_discovery_feature (
    id BIGSERIAL PRIMARY KEY,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    updated_by BIGINT,
    is_enable BOOLEAN NOT NULL DEFAULT TRUE,
    product_id BIGINT NOT NULL,
    week_key VARCHAR(16) NOT NULL,
    position INT NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'featured',
    title VARCHAR(500),
    checkout_url VARCHAR(2000),
    featured_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_relay_discovery_feature_product_week
    ON relay_discovery_feature (product_id, week_key)
    WHERE is_enable = TRUE;

CREATE INDEX IF NOT EXISTS ix_relay_discovery_feature_week
    ON relay_discovery_feature (week_key)
    WHERE is_enable = TRUE;

CREATE TABLE IF NOT EXISTS relay_discovery_digest (
    id BIGSERIAL PRIMARY KEY,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by BIGINT,
    updated_by BIGINT,
    is_enable BOOLEAN NOT NULL DEFAULT TRUE,
    week_key VARCHAR(16) NOT NULL,
    subject VARCHAR(500),
    body_html TEXT,
    status VARCHAR(32) NOT NULL DEFAULT 'composed',
    feature_count INT NOT NULL DEFAULT 0,
    sent_at TIMESTAMPTZ
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_relay_discovery_digest_week
    ON relay_discovery_digest (week_key)
    WHERE is_enable = TRUE;
