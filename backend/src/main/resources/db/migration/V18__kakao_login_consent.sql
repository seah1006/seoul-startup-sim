ALTER TABLE users DROP CONSTRAINT users_member_credentials,
    ADD COLUMN terms_agreed_at timestamptz,
    ADD COLUMN terms_version text,
    ADD CONSTRAINT users_member_credentials CHECK (
        role <> 'MEMBER' OR deleted_at IS NOT NULL OR kakao_id IS NOT NULL
        OR (login_id IS NOT NULL AND password_hash IS NOT NULL)
    );
