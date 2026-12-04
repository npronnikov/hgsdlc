#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
source runtime/wsl-scope.sh
export COMPOSE_PROJECT_NAME="${COMPOSE_PROJECT_NAME:-run-worker-lab-runtime}"
if [[ ! "$COMPOSE_PROJECT_NAME" =~ ^[a-z0-9][a-z0-9_-]*$ ]]; then
  printf 'Некорректное имя проекта Docker Compose.\n' >&2
  exit 1
fi

if lab_is_wsl; then
  lab_wsl_stop_scope
fi

lab_dir=$(pwd -P)
lab_root=${LAB_ROOT:-$lab_dir/build/runtime-data}
if [[ -d "$lab_root" ]]; then
  lab_root=$(cd -- "$lab_root" && pwd -P)
fi

panel_pids() {
  local port=${SERVER_PORT:-18100} fd process
  if command -v lsof >/dev/null; then
    if [[ -f "$lab_root/.supervisor-lock" ]] &&
        lsof -nP -a -t -u "$UID" "$lab_root/.supervisor-lock" 2>/dev/null; then
      return 0
    fi
    lsof -nP -a -t -u "$UID" -iTCP:"$port" -sTCP:LISTEN 2>/dev/null || true
  elif command -v ss >/dev/null; then
    ss -H -ltnp "sport = :$port" | { grep -oE 'pid=[0-9]+' || true; } | cut -d= -f2
  elif [[ -f "$lab_root/.supervisor-lock" ]]; then
    for fd in /proc/[0-9]*/fd/*; do
      [[ "$fd" -ef "$lab_root/.supervisor-lock" ]] || continue
      process=${fd#/proc/}
      printf '%s\n' "${process%%/*}"
    done
  fi
}

process_directory() {
  local pid=$1
  if [[ -L "/proc/$pid/cwd" ]]; then
    (cd -- "/proc/$pid/cwd" && pwd -P)
  else
    lsof -nP -a -p "$pid" -d cwd -Fn | sed -n 's/^n//p'
  fi
}

stop_java() {
  local pid=$1 executable state deadline
  executable=$(ps -p "$pid" -o comm=) || return 0
  [[ "${executable##*/}" == java ]] || return 0
  if ! kill -TERM "$pid" 2>/dev/null; then
    if ! kill -0 "$pid" 2>/dev/null; then
      return 0
    fi
    printf 'Не удалось остановить Java-процесс Lab с PID %s.\n' "$pid" >&2
    return 1
  fi
  deadline=$((SECONDS + 30))
  while state=$(ps -p "$pid" -o stat=) && [[ -n "$state" && ! "$state" =~ ^[[:space:]]*Z ]]; do
    if (( SECONDS >= deadline )); then
      printf 'Java-процесс Lab с PID %s ещё работает. PostgreSQL оставлен запущенным.\n' "$pid" >&2
      return 1
    fi
    sleep 0.2
  done
}

panel_jar=lab-control/build/libs/lab-control.jar
panel_pids | sort -u | while read -r pid; do
  args=$(ps -ww -p "$pid" -o args=) || continue
  [[ "$args " == *" -jar $panel_jar "* || "$args " == *" -jar $lab_dir/$panel_jar "* ]] || continue
  [[ $(process_directory "$pid" 2>/dev/null) == "$lab_dir" ]] || continue
  stop_java "$pid"
done

# Workers use ephemeral ports. Their working directories identify the lab instance.
ps -ww -u "$UID" -o pid= -o args= | while read -r pid args; do
  [[ "$args " == *" --server.port=0 "* && "$args" == *" --logging.file.name="*"/app.log" ]] || continue
  [[ $(process_directory "$pid" 2>/dev/null) == "$lab_root"/workers/* ]] || continue
  stop_java "$pid"
done

# Compose requires these values for interpolation when removing a container.
LAB_DB_PASSWORD=unused LAB_OBSERVER_PASSWORD=unused \
  docker compose rm --stop --force postgres

# The named data volume can outlive the container, including after a partial stop.
volumes=$(docker volume ls --quiet \
  --filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME" \
  --filter 'label=com.docker.compose.volume=lab-db')
if [[ -n "$volumes" ]]; then
  while IFS= read -r volume; do
    docker volume rm -- "$volume"
  done <<< "$volumes"
fi
