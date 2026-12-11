--liquibase formatted sql

--changeset hgd:141-backfill-published-flow-checksum-postgresql dbms:postgresql context:@worker-v2-schema
ALTER TABLE flows DISABLE TRIGGER trg_flows_forbid_published_mutation;
UPDATE flows
SET checksum = 'sha256:' || encode(sha256(convert_to(flow_yaml, 'UTF8')), 'hex')
WHERE status = 'PUBLISHED' AND (checksum IS NULL OR btrim(checksum) = '') AND btrim(flow_yaml) <> '';
ALTER TABLE flows ENABLE TRIGGER trg_flows_forbid_published_mutation;

--changeset hgd:141-backfill-published-flow-checksum-h2 dbms:h2 context:@worker-v2-schema
UPDATE flows
SET checksum = 'sha256:' || lower(rawtohex(hash('SHA-256', stringtoutf8(flow_yaml))))
WHERE status = 'PUBLISHED' AND (checksum IS NULL OR trim(checksum) = '') AND trim(flow_yaml) <> '';
