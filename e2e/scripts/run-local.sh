#!/usr/bin/env bash
#
# Единый скрипт локального запуска e2e (Playwright) на изолированных портах.
# Поднимает стенд (backend H2, профиль e2e — активирует заглушку claude-агента —
# + frontend vite preview с прокси /api), ждёт готовности, запускает Playwright,
# останавливает стенд. Несколько --instance идут параллельно без конфликтов по портам/файлам.
#
# Примеры:
#   e2e/scripts/run-local.sh                        # be :18080, fe :14173
#   e2e/scripts/run-local.sh -i 1                   # be :18081, fe :14174
#   e2e/scripts/run-local.sh -- tests/gate-rework   # аргументы в playwright
#   e2e/scripts/run-local.sh --skip-build           # переиспользовать frontend/dist
#   e2e/scripts/run-local.sh --keep-up              # не останавливать стенд (отладка)
#
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
E2E_DIR="$(dirname "$SCRIPT_DIR")"
REPO_ROOT="$(dirname "$E2E_DIR")"

INSTANCE=0
BACKEND_PORT=""
FRONTEND_PORT=""
BACKEND_PORT_BASE="${E2E_BACKEND_PORT_BASE:-18080}"
FRONTEND_PORT_BASE="${E2E_FRONTEND_PORT_BASE:-14173}"
SKIP_BUILD=0
SKIP_BACKEND=0
SKIP_FRONTEND=0
KEEP_UP=0
PW_ARGS=()

usage() {
  cat <<'EOF'
run-local.sh — изолированный стенд e2e (backend H2, профиль e2e + vite preview) + Playwright.

Использование:
  e2e/scripts/run-local.sh [опции] [-- <аргументы playwright>]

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
WORKSPACE_ROOT=""
if [[ "$SKIP_BACKEND" -eq 0 ]]; then
  WORKSPACE_ROOT="$(mktemp -d "$RUN_DIR/workspace.XXXXXX")"
fi

BACKEND_URL="http://127.0.0.1:$BACKEND_PORT"
FRONTEND_URL="http://127.0.0.1:$FRONTEND_PORT"

# JAVA_HOME: на этой машине java на PATH — системная заглушка macOS (открывает установщик);
# gradlew без JAVA_HOME подхватит её и завершится с ошибкой. Если JAVA_HOME уже задан —
# используем его, иначе берём homebrew JDK 21.
if [[ -z "${JAVA_HOME:-}" ]]; then
  export JAVA_HOME="/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
fi

echo "=== e2e stand [instance $INSTANCE] ==="
echo "  backend : $BACKEND_URL  (profile e2e)"
echo "  frontend: $FRONTEND_URL"
echo "  run dir : $RUN_DIR"
[[ -n "$WORKSPACE_ROOT" ]] && echo "  workspace: $WORKSPACE_ROOT"
echo "  java    : $JAVA_HOME"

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
  if [[ "$KEEP_UP" -eq 1 ]]; then
    echo "--- --keep-up: стенд оставлен запущенным (backend :$BACKEND_PORT, frontend :$FRONTEND_PORT) ---"
    return
  fi
  echo "--- teardown стенда [instance $INSTANCE] ---"
  for pid in "${PIDS[@]:-}"; do
    [[ -n "$pid" ]] && kill_tree "$pid"
  done
  if [[ -n "$WORKSPACE_ROOT" ]]; then
    rm -rf -- "$WORKSPACE_ROOT"
  fi
  exit "$code"
}
trap cleanup EXIT INT TERM

# --- backend (H2, профиль e2e — заглушка claude-агента) ---
if [[ "$SKIP_BACKEND" -eq 0 ]]; then
  echo "--- старт backend на :$BACKEND_PORT (SPRING_PROFILES_ACTIVE=e2e) ---"
  # ВАЖНО: порт/профиль передаём через env, а НЕ через --args. Приложение использует
  # Spring Shell, чей NonInteractiveShellRunner трактует program arguments как
  # shell-команду. Env-переменные Spring Boot биндит в server.port / spring.profiles.active,
  # а Spring Shell их не видит.
  (
    cd "$REPO_ROOT/backend"
    exec env SERVER_PORT="$BACKEND_PORT" SPRING_PROFILES_ACTIVE=e2e \
      HGSDLC_E2E_WORKSPACE_ROOT="$WORKSPACE_ROOT" \
      HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL="$BACKEND_URL" \
      ./gradlew bootRun --no-daemon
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
"$SCRIPT_DIR/wait-for.sh" "$BACKEND_URL/api/flows" 180
"$SCRIPT_DIR/wait-for.sh" "$FRONTEND_URL" 60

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
