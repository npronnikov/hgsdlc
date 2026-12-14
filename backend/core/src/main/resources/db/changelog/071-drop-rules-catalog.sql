-- liquibase formatted sql

-- changeset project:071-01
DELETE FROM publication_jobs WHERE entity_type = 'RULE';

-- changeset project:071-02
DELETE FROM publication_requests WHERE entity_type = 'RULE';

-- changeset project:071-03
DROP TABLE IF EXISTS rules CASCADE;
