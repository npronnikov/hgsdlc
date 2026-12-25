-- liquibase formatted sql


-- changeset audit:audit-007-seq-unique-constraint-postgresql dbms:postgresql
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT count(*) FROM information_schema.table_constraints WHERE lower(table_name) = 'user_activity_events' AND lower(constraint_name) = 'ux_uae_seq'
-- Внешний ключ на seq (audit-007-event-refs) требует уникального ограничения, а не индекса. Готовый
-- уникальный индекс audit-002 становится этим ограничением одной записью каталога: без перестройки
-- индекса и блокировки журнала на время перестройки. Имя индекса остаётся прежним. Индекс в команде
-- не квалифицируется схемой — его ищет search_path, поэтому на время транзакции изменения схема audit
-- ставится первой (SET LOCAL не выходит за пределы транзакции изменения).
SET LOCAL search_path TO audit, public;
ALTER TABLE audit.user_activity_events ADD CONSTRAINT ux_uae_seq UNIQUE USING INDEX ux_uae_seq;
-- changeset audit:audit-007-seq-unique-constraint-h2 dbms:h2
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT count(*) FROM information_schema.table_constraints WHERE lower(table_name) = 'user_activity_events' AND lower(constraint_name) = 'ux_uae_seq'
-- То же на H2: ограничению нужен собственный индекс, прежний уникальный индекс убираем — иначе
-- имя занято. Для встроенной базы перестройка индекса бесплатна.
DROP INDEX audit.ux_uae_seq;
ALTER TABLE audit.user_activity_events ADD CONSTRAINT ux_uae_seq UNIQUE (seq);
-- changeset audit:audit-007-event-refs
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT count(*) FROM information_schema.tables WHERE lower(table_name) = 'user_activity_event_refs'
-- Обратный индекс ссылок: какие сущности называет событие — объект события, проект, сессия и
-- идентификаторы из details. Ссылки — производные данные строки: записываются в одной транзакции
-- со строкой, а очистка удаляет их каскадом вместе со строкой.
-- Ссылки строк, записанных до изменения, восстанавливает audit-008.
-- Не более 64 ссылок на строку: показанные записи просмотра списка в индекс не входят.
CREATE TABLE audit.user_activity_event_refs (
    seq         BIGINT       NOT NULL REFERENCES audit.user_activity_events(seq) ON DELETE CASCADE,
    entity_type VARCHAR(64)  NOT NULL,
    entity_id   VARCHAR(128) NOT NULL,
    PRIMARY KEY (seq, entity_type, entity_id)
);
-- Поиск по идентификатору: сначала строки, где сущность названа, затем новые сверху
CREATE INDEX idx_uaer_entity_seq ON audit.user_activity_event_refs (entity_id, seq DESC);
