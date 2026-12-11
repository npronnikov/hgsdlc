-- liquibase formatted sql

-- changeset auth:135-identity-links
CREATE TABLE user_identity_links (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    issuer VARCHAR(255) NOT NULL,
    subject VARCHAR(255) NOT NULL,
    linked_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_identity_links_issuer_subject UNIQUE (issuer, subject),
    CONSTRAINT uq_identity_links_user_issuer UNIQUE (user_id, issuer)
);

CREATE INDEX idx_identity_links_issuer_subject ON user_identity_links(issuer, subject);
CREATE INDEX idx_identity_links_user_id ON user_identity_links(user_id);

-- JIT-пользователи OIDC: без пароля (вход только по токену IdP); без глобальной
-- роли — role nullable, безмолевой пользователь получает минимальный доступ
ALTER TABLE users ALTER COLUMN password_hash DROP NOT NULL;
ALTER TABLE users ALTER COLUMN role DROP NOT NULL;
