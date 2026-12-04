#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
source runtime/wsl-scope.sh

fail() {
  printf '%s\n' "$1" >&2
  exit 1
}

homebrew_jdk=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
if [[ -z "${JAVA_HOME:-}" && -x "$homebrew_jdk/bin/java" ]]; then
  export JAVA_HOME="$homebrew_jdk"
fi
java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
"$java" -version >/dev/null 2>&1 || fail 'Укажите JAVA_HOME для JDK 21.'

wsl_scope=
if [[ -z "${LAB_ACP_CGROUP_ROOT:-}" ]] && lab_is_wsl; then
  lab_wsl_check
  wsl_scope=$(lab_wsl_scope_name)
  if systemctl --user is-active --quiet "$wsl_scope"; then
    fail 'Стенд WSL2 уже запущен для этого каталога данных. Для полного перезапуска выполните ./stop.sh.'
  fi
elif [[ $(uname -s) == Linux && ! -d "${LAB_ACP_CGROUP_ROOT:-}" ]]; then
  fail 'Укажите LAB_ACP_CGROUP_ROOT с делегированным каталогом cgroup v2.'
fi

export COMPOSE_PROJECT_NAME="${COMPOSE_PROJECT_NAME:-run-worker-lab-runtime}"
[[ "$COMPOSE_PROJECT_NAME" =~ ^[a-z0-9][a-z0-9_-]*$ ]] || fail 'Некорректное имя проекта Docker Compose.'
credentials_file=".env.$COMPOSE_PROJECT_NAME"
observer_password_source='переменная LAB_OBSERVER_PASSWORD'

if [[ -z "${LAB_DB_PASSWORD:-}${LAB_OBSERVER_PASSWORD:-}" ]]; then
  if [[ ! -f "$credentials_file" ]]; then
    existing_volume=$(docker volume ls --quiet \
      --filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME" \
      --filter 'label=com.docker.compose.volume=lab-db')
    if [[ -n "$existing_volume" && ! -f "$credentials_file" ]]; then
      fail 'Том PostgreSQL уже существует. Экспортируйте прежние LAB_DB_PASSWORD и LAB_OBSERVER_PASSWORD.'
    fi

    db_password=$(openssl rand -hex 24)
    observer_password=$(openssl rand -hex 24)
    temporary_credentials=$(mktemp "$credentials_file.XXXXXX")
    trap 'rm -f -- "$temporary_credentials"' EXIT
    printf 'LAB_DB_PASSWORD=%s\nLAB_OBSERVER_PASSWORD=%s\n' "$db_password" "$observer_password" > "$temporary_credentials"
    # A concurrent start can publish its credentials first.
    if ! ln "$temporary_credentials" "$credentials_file" 2>/dev/null && [[ ! -f "$credentials_file" ]]; then
      fail "Не удалось сохранить пароли в $credentials_file."
    fi
    rm -f -- "$temporary_credentials"
    trap - EXIT
  fi

  while IFS='=' read -r name value; do
    case "$name" in
      LAB_DB_PASSWORD) LAB_DB_PASSWORD="$value" ;;
      LAB_OBSERVER_PASSWORD) LAB_OBSERVER_PASSWORD="$value" ;;
    esac
  done < "$credentials_file"
  observer_password_source="LAB_OBSERVER_PASSWORD в $PWD/$credentials_file"
fi

[[ -n "${LAB_DB_PASSWORD:-}" && -n "${LAB_OBSERVER_PASSWORD:-}" ]] \
  || fail 'Нужны оба пароля, LAB_DB_PASSWORD и LAB_OBSERVER_PASSWORD.'
export LAB_DB_PASSWORD LAB_OBSERVER_PASSWORD
export LAB_DB_USER=worker_lab LAB_OBSERVER_USER=lab_observer
export LAB_JDBC_URL="jdbc:postgresql://127.0.0.1:${LAB_PG_PORT:-18110}/hgsdlc_worker_lab"

bash runtime/build.sh cluster
./gradlew :lab-control:bootJar
docker compose up -d postgres

deadline=$((SECONDS + 30))
until docker compose exec -T postgres pg_isready -q -t 1 -h 127.0.0.1 -U worker_lab -d hgsdlc_worker_lab 2>/dev/null; do
  (( SECONDS < deadline )) || fail 'PostgreSQL не стал доступен за 30 секунд. Проверьте логи контейнера postgres.'
  sleep 1
done

docker compose exec -T postgres sh -eu -c '
  export PGCONNECT_TIMEOUT=3
  PGPASSWORD="$POSTGRES_PASSWORD" psql -X -w -h 127.0.0.1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT 1"
  PGPASSWORD="$LAB_OBSERVER_PASSWORD" psql -X -w -h 127.0.0.1 -U lab_observer -d "$POSTGRES_DB" -c "SELECT 1"
' >/dev/null || fail 'Проверьте LAB_DB_PASSWORD и LAB_OBSERVER_PASSWORD для этого тома PostgreSQL.'

panel_url="http://127.0.0.1:${SERVER_PORT:-18100}"
printf 'Панель                 %s/\n' "$panel_url"
printf 'Трассировка            %s/#journal\n' "$panel_url"
printf 'PostgreSQL             %s (%s)\n' "$LAB_JDBC_URL" "$LAB_OBSERVER_USER"
printf 'Пароль наблюдателя     %s\n' "$observer_password_source"
printf 'Порты JDWP             строки Listening for transport в %s/workers/*/*/worker.log\n' "${LAB_ROOT:-$PWD/build/runtime-data}"

debug_options='-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0'
loopback_options='-DsocksNonProxyHosts=127.0.0.1|localhost'
export JDK_JAVA_OPTIONS="${JDK_JAVA_OPTIONS:+$JDK_JAVA_OPTIONS }$debug_options $loopback_options"
export LAB_ACP_COMMAND="${LAB_ACP_COMMAND:-env NODE_TLS_REJECT_UNAUTHORIZED=0 qwen --acp --approval-mode=yolo}"
panel_command=("$java" -jar lab-control/build/libs/lab-control.jar)
if [[ -n "$wsl_scope" ]]; then
  exec systemd-run --user --scope --collect --slice=app.slice --unit="$wsl_scope" \
    --property=Delegate=yes --property=KillMode=control-group --description='Run Worker Lab' \
    -- bash runtime/wsl-scope.sh "$wsl_scope" "${panel_command[@]}"
fi
exec "${panel_command[@]}"
