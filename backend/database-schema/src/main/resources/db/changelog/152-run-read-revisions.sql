--liquibase formatted sql

--changeset hgd:152-run-read-revisions
-- No FK: child-only execution transactions acquire the read revision after all business row locks.
-- The Run purge transaction explicitly removes its revision row.
CREATE TABLE run_read_revisions (
    run_id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    revision BIGINT NOT NULL CHECK (revision >= 0)
);
INSERT INTO run_read_revisions (run_id, project_id, revision)
SELECT id, project_id, 0 FROM runs;
