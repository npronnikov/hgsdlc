#!/usr/bin/env bash
#
# Единый скрипт локального запуска e2e (Playwright) на изолированных портах.
# Запускает standalone на профиле e2e с временной H2 и frontend preview,
# ждёт миграций и готовности, запускает Playwright и останавливает стенд.
# Несколько --instance идут параллельно без конфликтов по портам и файлам.
#
# Примеры:
#   testing/e2e/scripts/run-local.sh                        # be :18080, fe :14173
#   testing/e2e/scripts/run-local.sh -i 1                   # be :18081, fe :14174
#   testing/e2e/scripts/run-local.sh -- tests/gate-rework   # аргументы в playwright
#   testing/e2e/scripts/run-local.sh --skip-build           # переиспользовать frontend/dist
#   testing/e2e/scripts/run-local.sh --keep-up              # не останавливать стенд (отладка)
#
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
E2E_DIR="$(dirname "$SCRIPT_DIR")"
REPO_ROOT="$(cd "$E2E_DIR/../.." && pwd -P)"

INSTANCE=0
BACKEND_PORT=""
FRONTEND_PORT=""
BACKEND_PORT_BASE="${E2E_BACKEND_PORT_BASE:-18080}"
FRONTEND_PORT_BASE="${E2E_FRONTEND_PORT_BASE:-14173}"
SKIP_BUILD=0
SKIP_BACKEND=0
SKIP_FRONTEND=0
KEEP_UP=0
STAND_READY=0
PW_ARGS=()

usage() {
  cat <<'EOF'
run-local.sh — standalone e2e с файловой H2, vite preview и Playwright.

Использование:
  testing/e2e/scripts/run-local.sh [опции] [-- <аргументы playwright>]

Опции:
  -i, --instance N        Индекс стенда (по умолчанию 0). Порты = base + N.
  -b, --backend-port P    Явный порт backend (перекрывает --instance).
  -f, --frontend-port P   Явный порт vite preview (перекрывает --instance).
      --skip-build        Не пересобирать frontend (использовать frontend/dist).
      --skip-backend      Не поднимать backend (уже запущен на backend-port).
      --skip-frontend     Не поднимать preview (уже запущен на frontend-port).
      --keep-up           Не останавливать стенд после прогона (для отладки).
  -h, --help              Показать эту справку.
  --                      Всё после -- уходит как аргументы в `playwright test`.
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    -i|--instance)      INSTANCE="$2"; shift 2 ;;
    -b|--backend-port)  BACKEND_PORT="$2"; shift 2 ;;
    -f|--frontend-port) FRONTEND_PORT="$2"; shift 2 ;;
    --skip-build)       SKIP_BUILD=1; shift ;;
    --skip-backend)     SKIP_BACKEND=1; shift ;;
    --skip-frontend)    SKIP_FRONTEND=1; shift ;;
    --keep-up)          KEEP_UP=1; shift ;;
    -h|--help)          usage; exit 0 ;;
    --)                 shift; PW_ARGS=("$@"); break ;;
    *)                  echo "Неизвестная опция: $1" >&2; usage; exit 2 ;;
  esac
done

: "${BACKEND_PORT:=$((BACKEND_PORT_BASE + INSTANCE))}"
: "${FRONTEND_PORT:=$((FRONTEND_PORT_BASE + INSTANCE))}"

if [[ "$SKIP_BACKEND" -eq 0 && -z "${HGSDLC_SECRET_STORE_ENCRYPTION_KEY:-}" ]]; then
  echo "HGSDLC_SECRET_STORE_ENCRYPTION_KEY is required; generate it once with openssl rand -base64 32" >&2
  exit 2
fi
if [[ "$SKIP_BACKEND" -eq 1 && "${E2E_ALLOW_EXTERNAL_BACKEND:-}" != "1" ]]; then
  echo "--skip-backend requires E2E_ALLOW_EXTERNAL_BACKEND=1; verify the target is a disposable e2e backend" >&2
  exit 2
fi

port_is_free() {
  node -e 'const net = require("node:net"); const s = net.createServer(); s.once("error", () => process.exit(1)); s.listen(Number(process.argv[1]), "127.0.0.1", () => s.close(() => process.exit(0)));' "$1"
}
if [[ "$SKIP_BACKEND" -eq 0 ]] && ! port_is_free "$BACKEND_PORT"; then
  echo "Backend port $BACKEND_PORT is occupied; refusing to attach to another stand" >&2
  exit 2
fi
if [[ "$SKIP_FRONTEND" -eq 0 ]] && ! port_is_free "$FRONTEND_PORT"; then
  echo "Frontend port $FRONTEND_PORT is occupied; refusing to attach to another stand" >&2
  exit 2
fi

RUN_DIR="$E2E_DIR/.run/inst-$INSTANCE"
mkdir -p "$RUN_DIR/test-results" "$RUN_DIR/report"
STAND_DIR=""
WORKSPACE_ROOT=""

BACKEND_URL="http://127.0.0.1:$BACKEND_PORT"
FRONTEND_URL="http://127.0.0.1:$FRONTEND_PORT"

HOST_OS="$(uname -s)"
if [[ -z "${JAVA_HOME:-}" && "$HOST_OS" == Darwin ]]; then
  JAVA_HOME="$(/usr/libexec/java_home -F -v 21 2>/dev/null || true)"
  if [[ -n "$JAVA_HOME" ]]; then
    export JAVA_HOME
  fi
fi

echo "=== e2e stand [instance $INSTANCE] ==="
echo "  backend : $BACKEND_URL  (profile e2e)"
echo "  frontend: $FRONTEND_URL"
echo "  run dir : $RUN_DIR"
echo "  java    : ${JAVA_HOME:-java из PATH}"

PIDS=()

kill_tree() {
  local pid="$1"
  for child in $(pgrep -P "$pid" 2>/dev/null || true); do
    kill_tree "$child"
  done
  kill "$pid" 2>/dev/null || true
}

cleanup() {
  local code=$?
  if [[ "$KEEP_UP" -eq 1 && "$STAND_READY" -eq 1 ]]; then
    echo "--- --keep-up: стенд оставлен запущенным (backend :$BACKEND_PORT, frontend :$FRONTEND_PORT) ---"
    return
  fi
  echo "--- teardown стенда [instance $INSTANCE] ---"
  for pid in "${PIDS[@]:-}"; do
    [[ -n "$pid" ]] && kill_tree "$pid"
  done
  for pid in "${PIDS[@]:-}"; do
    [[ -n "$pid" ]] && wait "$pid" 2>/dev/null || true
  done
  if [[ -n "$STAND_DIR" ]]; then
    rm -rf -- "$STAND_DIR"
  fi
  exit "$code"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# --- запуск backend с автоматической миграцией H2 ---
if [[ "$SKIP_BACKEND" -eq 0 ]]; then
  SUPERVISOR_PATH="${HGSDLC_PROCESS_SUPERVISOR_PATH:-}"
  case "$HOST_OS" in
    Darwin) ;;
    Linux)
      if [[ -z "${HGSDLC_WORKER_PROCESS_CGROUP:-}" ]]; then
        if [[ -z "$SUPERVISOR_PATH" ]]; then
          SUPERVISOR_PATH="$REPO_ROOT/native/process-supervisor/target/release/hgsdlc-process-supervisor"
          if [[ ! -x "$SUPERVISOR_PATH" ]]; then
            SUPERVISOR_PATH=/usr/local/bin/hgsdlc-process-supervisor
          fi
        fi
        if [[ ! -f "$SUPERVISOR_PATH" || ! -x "$SUPERVISOR_PATH" ]]; then
          echo 'Linux: соберите native/process-supervisor командой cargo build --release --locked или задайте HGSDLC_PROCESS_SUPERVISOR_PATH.' >&2
          exit 2
        fi
        if [[ "$SUPERVISOR_PATH" != /* ]]; then
          SUPERVISOR_PATH="$(pwd -P)/$SUPERVISOR_PATH"
        fi
      fi
      ;;
    *)
      echo "Standalone e2e поддерживает Linux и macOS, обнаружена ОС $HOST_OS." >&2
      exit 2
      ;;
  esac

  STAND_DIR="$(mktemp -d "$RUN_DIR/stand.XXXXXX")"
  DATABASE_PATH="$STAND_DIR/database"
  DATABASE_URL="jdbc:h2:file:$DATABASE_PATH;MODE=PostgreSQL"
  WORKSPACE_ROOT="$STAND_DIR/workspace"
  mkdir "$WORKSPACE_ROOT"
  VOLUME_ID="$(node -p "require('node:crypto').randomUUID()")"
  printf '%s\n' "$VOLUME_ID" > "$WORKSPACE_ROOT/.hgsdlc-volume-id"
  echo "  workspace: $WORKSPACE_ROOT"

  # Liquibase и приложение подключаются к одному новому файлу даже при наличии
  # настроек datasource для другого окружения в родительском процессе.
  BACKEND_ENV=(
    SPRING_APPLICATION_JSON=
    SPRING_PROFILES_ACTIVE=e2e
    SPRING_DATASOURCE_URL="$DATABASE_URL"
    SPRING_DATASOURCE_HIKARI_JDBC_URL="$DATABASE_URL"
    SPRING_DATASOURCE_DRIVER_CLASS_NAME=org.h2.Driver
    SPRING_DATASOURCE_USERNAME=sa
    SPRING_DATASOURCE_PASSWORD=
    SPRING_DATASOURCE_HIKARI_USERNAME=sa
    SPRING_DATASOURCE_HIKARI_PASSWORD=
    SPRING_LIQUIBASE_ENABLED=true
    SPRING_LIQUIBASE_DROP_FIRST=false
    HGSDLC_E2E_DB_PATH="$DATABASE_PATH"
    LOGGING_FILE_NAME=
    SERVER_ADDRESS=127.0.0.1
    SERVER_PORT="$BACKEND_PORT"
    HGSDLC_APPLICATION_ROLE=standalone
    HGSDLC_E2E_WORKSPACE_ROOT="$WORKSPACE_ROOT"
    HGSDLC_WORKER_WORKSPACE_ROOT="$WORKSPACE_ROOT"
    HGSDLC_WORKER_WORKSPACE_VOLUME_ID="$VOLUME_ID"
    HGSDLC_WORKER_ENDPOINT="$BACKEND_URL"
    HGSDLC_PROCESS_SUPERVISOR_PATH="$SUPERVISOR_PATH"
    HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL="$BACKEND_URL"
  )
  echo "--- старт backend на :$BACKEND_PORT (SPRING_PROFILES_ACTIVE=e2e) ---"
  (
    cd "$REPO_ROOT/backend" || exit
    # Унаследованные параметры JVM и Liquibase могут переопределить настройки стенда.
    unset JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS
    unset SPRING_LIQUIBASE_URL SPRING_LIQUIBASE_USER SPRING_LIQUIBASE_PASSWORD \
      SPRING_LIQUIBASE_DRIVER_CLASS_NAME SPRING_LIQUIBASE_CHANGE_LOG SPRING_LIQUIBASE_CONTEXTS
    exec env "${BACKEND_ENV[@]}" ./gradlew :standalone:bootRunE2e --no-daemon --build-cache
  ) > "$RUN_DIR/backend.log" 2>&1 &
  PIDS+=("$!")
fi

# --- frontend build + preview ---
if [[ "$SKIP_FRONTEND" -eq 0 ]]; then
  if [[ "$SKIP_BUILD" -eq 0 ]]; then
    echo "--- сборка frontend (npm run build) ---"
    ( cd "$REPO_ROOT/frontend" && NODE_OPTIONS=--max-old-space-size=4096 npm run build ) \
      > "$RUN_DIR/frontend-build.log" 2>&1
  else
    echo "--- пропуск сборки frontend (--skip-build) ---"
  fi
  echo "--- старт vite preview на :$FRONTEND_PORT (proxy /api → $BACKEND_URL) ---"
  (
    cd "$REPO_ROOT/frontend"
    exec env VITE_API_TARGET="$BACKEND_URL" VITE_PREVIEW_PORT="$FRONTEND_PORT" \
      npm run preview -- --port "$FRONTEND_PORT" --strictPort
  ) > "$RUN_DIR/frontend.log" 2>&1 &
  PIDS+=("$!")
fi

# --- ждём готовности стенда ---
echo "--- ожидание готовности стенда ---"
if ! "$SCRIPT_DIR/wait-for.sh" "$BACKEND_URL/actuator/health/readiness" 180 200; then
  if [[ "$SKIP_BACKEND" -eq 0 ]]; then
    echo "Лог запуска backend: $RUN_DIR/backend.log" >&2
  fi
  exit 1
fi
"$SCRIPT_DIR/wait-for.sh" "$FRONTEND_URL" 60 200
STAND_READY=1

# --- прогон Playwright с изолированным состоянием и отчётами ---
echo "--- запуск Playwright ---"
set +e
(
  cd "$E2E_DIR"
  E2E_BASE_URL="$FRONTEND_URL" \
  E2E_EXPECTED_WORKSPACE_ROOT="$WORKSPACE_ROOT" \
  E2E_STORAGE_STATE="$RUN_DIR/storageState.json" \
  PLAYWRIGHT_HTML_REPORT="$RUN_DIR/report" \
    npx playwright test --output="$RUN_DIR/test-results" ${PW_ARGS[@]+"${PW_ARGS[@]}"}
)
PW_EXIT=$?
set -e

echo "=== instance $INSTANCE: playwright exit=$PW_EXIT ==="
echo "    отчёт: npx playwright show-report \"$RUN_DIR/report\""
exit "$PW_EXIT"
