--liquibase formatted sql

--changeset hgd:159-auth-session-token-hash dbms:postgresql,h2
DELETE FROM sessions;
DROP INDEX idx_sessions_token;
ALTER TABLE sessions DROP COLUMN token;
ALTER TABLE sessions ADD COLUMN token_hash VARCHAR(64) NOT NULL;
ALTER TABLE sessions ADD CONSTRAINT chk_sessions_token_hash_length CHECK (CHAR_LENGTH(token_hash) = 64);
CREATE UNIQUE INDEX idx_sessions_token_hash ON sessions(token_hash);
CREATE INDEX idx_sessions_expires_at ON sessions(expires_at);

--changeset hgd:159-worker-session-authentication dbms:postgresql splitStatements:false
DO $migration$
BEGIN
    IF to_regprocedure('public.hgsdlc_worker_session_user(text)') IS NOT NULL THEN
        CREATE OR REPLACE FUNCTION public.hgsdlc_worker_session_user(worker_token text)
        RETURNS uuid
        LANGUAGE sql STABLE STRICT SECURITY DEFINER
        SET search_path = pg_catalog, pg_temp
        AS $function$
            SELECT session.user_id
            FROM public.sessions AS session
            WHERE session.token_hash = worker_token AND session.expires_at >= statement_timestamp()
        $function$;
    END IF;
END;
$migration$;
