-- Права ролей на схему журнала действий audit (PostgreSQL).
--
-- Журнал живёт в отдельной схеме audit (изменение audit-006). Приложению в ней дано только то, что нужно для
-- записи и чтения: добавлять и читать строки, держать аренду фоновых работ, а также писать и читать
-- обратный индекс ссылок на сущности (user_activity_event_refs).
-- Ссылки удаляет сама база вместе со строкой события: отдельного права на удаление у роли нет. Обновлять строки журнала роль не может — записанное событие не правится даже
-- учётной записью приложения. Удалять строки роль приложения тоже не может: чтение, вставка и удаление разделены,
-- и удаляет только задание очистки — под отдельной ролью очистки (maintenance_user).
--
-- Роль приложения создаёт sql/app-role.sh (он выдаёт и эти права, когда таблицы журнала уже есть). На существующей
-- базе после обновления до версии со схемой audit выполните скрипт один раз от владельца базы:
--   psql -U <владелец> -d <база> -v ON_ERROR_STOP=1 -v app_user=<роль приложения> -f deploy/sql/audit-schema-grants.sql
-- Без ON_ERROR_STOP ошибка одной команды не меняет код возврата, и частично выданные права выглядят как
-- успех. Роль очистки задаётся тем же запуском с добавлением -v maintenance_user=<роль очистки>.
-- Повторяйте после каждого обновления, добавляющего объекты в схему audit, и после каждого
-- восстановления базы из резервной копии. Пока приложение подключается
-- владельцем, скрипт избыточен: у владельца и так все права.
--
-- Роль очистки: учётная запись для входа (CREATE ROLE … LOGIN) создаёт владелец базы; права ей выдаёт этот
-- скрипт, когда имя передано переменной (psql -v maintenance_user=<роль очистки>), либо app-role.sh, когда
-- в окружении сервиса postgres задан USER_AUDIT_DB_MAINTENANCE_USERNAME. Приложение подключается ею через
-- USER_AUDIT_DB_MAINTENANCE_URL / USER_AUDIT_DB_MAINTENANCE_USERNAME / USER_AUDIT_DB_MAINTENANCE_PASSWORD (роль API).
-- Без роли очистки удаление идёт ролью приложения, и база ему отказывает: строки остаются в журнале.
--
-- Право UPDATE на user_activity_job_lease нужно самому журналу: фоновые работы берут и продлевают аренду.
-- Ожидаемый результат проверки в конце: user_activity_events — INSERT, SELECT;
-- user_activity_event_refs — INSERT, SELECT; user_activity_job_lease — SELECT, UPDATE;
-- user_activity_quarantine — INSERT, SELECT. У роли очистки, когда она задана: user_activity_events —
-- DELETE, SELECT; user_activity_job_lease — SELECT, UPDATE (плюс CONNECT на базу и USAGE на схему).

-- Права начинаются с отзыва: таблица, перенесённая в схему audit из основной, уносит с собой прежние
-- права роли (предварительный выпуск журнала выдавал ей и UPDATE, и DELETE на события).
REVOKE ALL ON TABLE audit.user_activity_events, audit.user_activity_event_refs, audit.user_activity_job_lease,
    audit.user_activity_quarantine
    FROM :"app_user";
GRANT USAGE ON SCHEMA audit TO :"app_user";
GRANT SELECT, INSERT ON TABLE audit.user_activity_events TO :"app_user";
GRANT SELECT, INSERT ON TABLE audit.user_activity_event_refs TO :"app_user";
-- карантин читателя топика: записи, не принятые схемой; роль не правит и не удаляет их
GRANT SELECT, INSERT ON TABLE audit.user_activity_quarantine TO :"app_user";
GRANT USAGE, SELECT ON SEQUENCE audit.user_activity_quarantine_id_seq TO :"app_user";
GRANT SELECT, UPDATE ON TABLE audit.user_activity_job_lease TO :"app_user";
GRANT USAGE, SELECT ON SEQUENCE audit.user_activity_event_seq TO :"app_user";

-- Роль очистки (переменная maintenance_user задана): входить в базу, читать и удалять строки,
-- держать аренду очистки.
-- Ссылки удаляет база каскадом вместе со строкой — права на таблицу ссылок роли не нужно.
\if :{?maintenance_user}
    -- CONNECT выдаётся явно: в закрытой базе это право отозвано у PUBLIC, и без него роль не подключится
    SELECT current_database() AS audit_db \gset
    GRANT CONNECT ON DATABASE :"audit_db" TO :"maintenance_user";
    REVOKE ALL ON TABLE audit.user_activity_events, audit.user_activity_job_lease FROM :"maintenance_user";
    GRANT USAGE ON SCHEMA audit TO :"maintenance_user";
    GRANT SELECT, DELETE ON TABLE audit.user_activity_events TO :"maintenance_user";
    GRANT SELECT, UPDATE ON TABLE audit.user_activity_job_lease TO :"maintenance_user";
\endif

-- Проверка: какие права у роли приложения в схеме журнала
SELECT table_name, string_agg(privilege_type, ', ' ORDER BY privilege_type) AS privileges
FROM information_schema.role_table_grants
WHERE grantee = :'app_user' AND table_schema = 'audit'
GROUP BY table_name ORDER BY table_name;
\if :{?maintenance_user}
SELECT table_name, string_agg(privilege_type, ', ' ORDER BY privilege_type) AS privileges
FROM information_schema.role_table_grants
WHERE grantee = :'maintenance_user' AND table_schema = 'audit'
GROUP BY table_name ORDER BY table_name;
\endif
