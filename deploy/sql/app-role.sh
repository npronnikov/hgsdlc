#!/usr/bin/env bash
# Роль приложения (PostgreSQL) — необязательное ужесточение прав: приложение работает с таблицами
# без прав владельца, а в схеме журнала действий audit не может обновлять и удалять строки: удаляет
# их только задание очистки под ролью очистки (USER_AUDIT_DB_MAINTENANCE_USERNAME в окружении сервиса postgres).
#
# Роль очистки — необязательная отдельная учётная запись: вход в базу, чтение и удаление строк журнала,
# аренда очистки. Учётную запись для входа (CREATE ROLE … LOGIN) создаёт владелец базы; скрипт только
# выдаёт ей права, и лишь когда роль уже существует. Выдаётся только вместе с ролью приложения: без
# POSTGRES_APP_USER и POSTGRES_APP_PASSWORD скрипт завершается до выдачи прав.
#
# Пока роль не задана, приложение подключается к базе владельцем (POSTGRES_USER) — как прежде, и никаких
# ограничений нет: для владельца они и не действуют.
#
# Журнал действий живёт в отдельной схеме audit (изменение audit-006 журнального changelog). При первом старте postgres в Compose
# этой схемы ещё нет — права на неё выдаются, только когда таблицы журнала появились: после первой
# миграции (запуск от владельца) выполните скрипт ещё раз вручную — и после каждого обновления, которое добавляет
# объекты в схему audit. Тот же набор прав отдельным файлом — sql/audit-schema-grants.sql.
#
# Как применяется:
#   - первый старт сервиса postgres в Compose: скрипт примонтирован в /docker-entrypoint-initdb.d/
#     и выполняется один раз, пока каталог данных пуст; POSTGRES_APP_USER, POSTGRES_APP_PASSWORD и
#     USER_AUDIT_DB_MAINTENANCE_USERNAME приходят из окружения сервиса (.env);
#   - существующая установка: выполните его вручную внутри контейнера postgres — переменные
#     возьмутся из окружения сервиса:
#       docker compose -f deploy/compose.prod.yml exec postgres bash /docker-entrypoint-initdb.d/20-app-role.sh
#
# Роль получает право входить в базу и работать с объектами, которые уже есть, и с теми, что владелец
# создаст позже (миграции). Схему меняет владелец: при обновлении с новыми миграциями новую версию
# один раз запускают от POSTGRES_USER (не задавая роль приложения), и только затем — от роли приложения.
set -Eeuo pipefail

if [ -z "${POSTGRES_APP_USER:-}" ] || [ -z "${POSTGRES_APP_PASSWORD:-}" ]; then
    echo "POSTGRES_APP_USER or POSTGRES_APP_PASSWORD is not set: the application role is not created" >&2
    if [ -n "${USER_AUDIT_DB_MAINTENANCE_USERNAME:-}" ]; then
        echo "USER_AUDIT_DB_MAINTENANCE_USERNAME is ignored: the journal purge role is granted only together with the application role" >&2
    fi
    exit 0
fi

psql_args=(-v ON_ERROR_STOP=1
    -v app_user="$POSTGRES_APP_USER"
    -v app_password="$POSTGRES_APP_PASSWORD"
    -v app_db="${POSTGRES_DB:-}")
# роль очистки журнала: права ей выдаются, только когда имя задано — пустое имя означало бы пустую роль
if [ -n "${USER_AUDIT_DB_MAINTENANCE_USERNAME:-}" ]; then
    psql_args+=(-v maintenance_user="$USER_AUDIT_DB_MAINTENANCE_USERNAME")
fi

psql "${psql_args[@]}" -U "$POSTGRES_USER" -d "$POSTGRES_DB" <<'EOSQL'
SELECT count(*)::int AS app_role_exists FROM pg_roles WHERE rolname = :'app_user' \gset
\if :app_role_exists
    ALTER ROLE :"app_user" WITH LOGIN PASSWORD :'app_password';
\else
    CREATE ROLE :"app_user" WITH LOGIN PASSWORD :'app_password';
\endif

GRANT CONNECT ON DATABASE :"app_db" TO :"app_user";
GRANT USAGE ON SCHEMA public TO :"app_user";
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO :"app_user";
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO :"app_user";
ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO :"app_user";
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO :"app_user";

-- журнал действий: отдельная схема audit. Пока таблиц в ней нет (первый старт до миграций), права не выдаются.
-- Условие — через \gset и \if: внутри dollar-кавычек psql не подставляет переменные, и DO-блок с :"app_user"
-- не выполняется.
SELECT to_regclass('audit.user_activity_events') IS NOT NULL AS audit_ready,
       to_regclass('audit.user_activity_event_refs') IS NOT NULL AS audit_refs_ready,
       to_regclass('audit.user_activity_quarantine') IS NOT NULL AS audit_quarantine_ready \gset
\if :audit_ready
    -- с отзыва: таблица, перенесённая в схему audit, уносит права, выданные ей в основной схеме
    REVOKE ALL ON TABLE audit.user_activity_events, audit.user_activity_job_lease FROM :"app_user";
    \if :audit_refs_ready
        REVOKE ALL ON TABLE audit.user_activity_event_refs FROM :"app_user";
    \endif
    \if :audit_quarantine_ready
        REVOKE ALL ON TABLE audit.user_activity_quarantine FROM :"app_user";
    \endif
    GRANT USAGE ON SCHEMA audit TO :"app_user";
    -- удаляет строки только роль очистки: у роли приложения — чтение и вставка
    GRANT SELECT, INSERT ON TABLE audit.user_activity_events TO :"app_user";
    -- обратный индекс ссылок на сущности (поиск журнала по идентификатору); на базе до его появления нет
    \if :audit_refs_ready
        GRANT SELECT, INSERT ON TABLE audit.user_activity_event_refs TO :"app_user";
    \endif
    -- карантин читателя топика: только INSERT и SELECT
    \if :audit_quarantine_ready
        GRANT SELECT, INSERT ON TABLE audit.user_activity_quarantine TO :"app_user";
        GRANT USAGE, SELECT ON SEQUENCE audit.user_activity_quarantine_id_seq TO :"app_user";
    \endif
    GRANT SELECT, UPDATE ON TABLE audit.user_activity_job_lease TO :"app_user";
    GRANT USAGE, SELECT ON SEQUENCE audit.user_activity_event_seq TO :"app_user";
    -- роль очистки журнала (USER_AUDIT_DB_MAINTENANCE_USERNAME задан в окружении сервиса postgres): входить в базу,
    -- читать и удалять строки, держать аренду очистки. Учётную запись для входа (CREATE ROLE … LOGIN) создаёт
    -- владелец базы; ссылки удаляет база каскадом вместе со строкой.
    \if :{?maintenance_user}
        SELECT count(*)::int AS purge_role_exists FROM pg_roles WHERE rolname = :'maintenance_user' \gset
        \if :purge_role_exists
            GRANT CONNECT ON DATABASE :"app_db" TO :"maintenance_user";
            GRANT USAGE ON SCHEMA audit TO :"maintenance_user";
            GRANT SELECT, DELETE ON TABLE audit.user_activity_events TO :"maintenance_user";
            GRANT SELECT, UPDATE ON TABLE audit.user_activity_job_lease TO :"maintenance_user";
        \else
            \echo "USER_AUDIT_DB_MAINTENANCE_USERNAME names a role that does not exist: create it (CREATE ROLE ... LOGIN) and re-run; the journal purge is refused until then"
        \endif
    \endif
\endif
EOSQL
