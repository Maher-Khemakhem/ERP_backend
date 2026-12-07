-- Refresh tokens let a client renew its short-lived access token without asking for the password again.
-- Only a SHA-256 hash of each token is stored. Tokens rotate on every use: the used token is revoked and
-- points at its replacement. Presenting an already-rotated token (after a short grace period) revokes the
-- whole family (same login), because it means the token was copied.
CREATE TABLE public.auth_refresh_token (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES public.app_user(id) ON DELETE CASCADE,
    family_id UUID NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    replaced_by_id UUID,
    CONSTRAINT ux_auth_refresh_token_hash UNIQUE (token_hash)
);

CREATE INDEX ix_auth_refresh_token_user ON public.auth_refresh_token (user_id);
CREATE INDEX ix_auth_refresh_token_family ON public.auth_refresh_token (family_id);
