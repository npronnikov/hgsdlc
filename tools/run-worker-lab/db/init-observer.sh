#!/bin/sh
set -eu
psql --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" --set ON_ERROR_STOP=1 \
  --set "observer_password=$LAB_OBSERVER_PASSWORD" <<'SQL'
CREATE ROLE lab_observer LOGIN PASSWORD :'observer_password';
GRANT CONNECT ON DATABASE hgsdlc_worker_lab TO lab_observer;
SQL
psql --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" --set ON_ERROR_STOP=1 \
  --set "worker_role=$POSTGRES_USER" <<'SQL'
ALTER DEFAULT PRIVILEGES FOR ROLE :"worker_role" GRANT SELECT ON TABLES TO lab_observer;
SQL
