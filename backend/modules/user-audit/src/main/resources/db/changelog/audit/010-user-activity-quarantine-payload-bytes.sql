-- liquibase formatted sql


-- changeset audit:audit-010-quarantine-payload-bytes-postgresql dbms:postgresql
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT count(*) FROM information_schema.columns WHERE lower(table_schema) = 'audit' AND lower(table_name) = 'user_activity_quarantine' AND lower(column_name) = 'payload' AND lower(data_type) = 'bytea'
-- Тело отвергнутой записи хранится байтами. В text PostgreSQL не хранит нулевой знак: запись с ним
-- не принимал сам карантин, и одна такая запись останавливала читателя топика. Прежние тела
-- переводятся в UTF-8 — теми же байтами, какими они пришли.
ALTER TABLE audit.user_activity_quarantine ALTER COLUMN payload TYPE bytea USING CONVERT_TO(payload, 'UTF8');
-- changeset audit:audit-010-quarantine-payload-bytes-h2 dbms:h2
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT count(*) FROM information_schema.columns WHERE lower(table_schema) = 'audit' AND lower(table_name) = 'user_activity_quarantine' AND lower(column_name) = 'payload' AND lower(data_type) = 'binary varying'
-- То же на H2.
ALTER TABLE audit.user_activity_quarantine ALTER COLUMN payload SET DATA TYPE VARBINARY USING STRINGTOUTF8(payload);
