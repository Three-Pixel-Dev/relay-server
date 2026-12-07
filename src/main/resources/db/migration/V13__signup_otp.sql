-- Signup email OTP codes (hashed, single-use, expiry). Run manually in prod when ddl-auto is validate/none.
CREATE TABLE IF NOT EXISTS relay_signup_otp (
    id BIGSERIAL PRIMARY KEY,
    email VARCHAR(255) NOT NULL,
    code_hash VARCHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at TIMESTAMPTZ,
    attempt_count INT NOT NULL DEFAULT 0,
    last_sent_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    created_by BIGINT,
    updated_by BIGINT,
    is_enable BOOLEAN NOT NULL DEFAULT true
);

CREATE INDEX IF NOT EXISTS idx_relay_signup_otp_email
    ON relay_signup_otp(email);

CREATE INDEX IF NOT EXISTS idx_relay_signup_otp_email_unused
    ON relay_signup_otp(email)
    WHERE used_at IS NULL;
