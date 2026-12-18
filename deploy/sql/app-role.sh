#!/usr/bin/env bash
# Роль приложения (PostgreSQL) — необязательное ужесточение прав на таблицы журнала действий.
#
# Пока роль не задана, приложение подключается к базе владельцем (POSTGRES_USER) — как прежде, и скрипт
# audit-journal-grants.sql ничего не меняет: для владельца REVOKE не действует. С ролью приложения
# приложение работает с таблицами без прав владельца, и скрипт действительно снимает у него UPDATE
# на user_activity_events.
#
# Как применяется:
#   - первый старт сервиса postgres в Compose: скрипт примонтирован в /docker-entrypoint-initdb.d/
#     и выполняется один раз, пока каталог данных пуст; POSTGRES_APP_USER и POSTGRES_APP_PASSWORD
#     приходят из окружения сервиса (.env);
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
    exit 0
fi

psql -v ON_ERROR_STOP=1 \
    -v app_user="$POSTGRES_APP_USER" \
    -v app_password="$POSTGRES_APP_PASSWORD" \
    -v app_db="${POSTGRES_DB:-}" \
    -U "$POSTGRES_USER" -d "$POSTGRES_DB" <<'EOSQL'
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
EOSQL
