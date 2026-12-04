#!/usr/bin/env bash

lab_is_wsl() {
  [[ $(uname -s) == Linux ]] || return 1
  local release
  release=$(uname -r)
  [[ -n "${WSL_DISTRO_NAME:-}" || "${release,,}" == *microsoft-standard* ]]
}

lab_wsl_scope_name() {
  local data_root digest
  data_root=$(realpath -m -- "${LAB_ROOT:-./build/runtime-data}") || return
  digest=$(printf '%s' "$data_root" | sha256sum) || return
  printf 'run-worker-lab-%s.scope\n' "${digest%% *}"
}

lab_wsl_fail() {
  printf '%s\n' "$1" >&2
  exit 1
}

lab_wsl_user_manager() {
  local runtime_dir="/run/user/$UID"
  if [[ -z "${XDG_RUNTIME_DIR:-}" && -d "$runtime_dir" && -O "$runtime_dir" ]]; then
    export XDG_RUNTIME_DIR="$runtime_dir"
  fi
  systemctl --user show-environment >/dev/null 2>&1
}

lab_wsl_check() {
  [[ -f /sys/fs/cgroup/cgroup.controllers ]] \
    || lab_wsl_fail 'Для Run Worker Lab нужен дистрибутив WSL2 с cgroup v2.'
  lab_wsl_user_manager \
    || lab_wsl_fail 'Включите systemd в WSL2 и запустите ./start.sh из сеанса обычного пользователя.'

  local libc_version
  libc_version=$(getconf GNU_LIBC_VERSION 2>/dev/null) \
    || lab_wsl_fail 'Для Run Worker Lab нужен дистрибутив с glibc 2.39+, например Ubuntu 24.04.'
  printf '2.39\n%s\n' "${libc_version#glibc }" | sort -VC \
    || lab_wsl_fail 'Для Run Worker Lab нужен дистрибутив с glibc 2.39+, например Ubuntu 24.04.'
}

lab_current_cgroup() {
  sed -n 's/^0:://p' /proc/self/cgroup
}

lab_wsl_stop_scope() {
  if ! lab_wsl_user_manager; then
    [[ -n "${LAB_ACP_CGROUP_ROOT:-}" || $(< /proc/1/comm) != systemd ]] && return 0
    lab_wsl_fail 'Нет соединения с пользовательским systemd. Выполните ./stop.sh в сеансе пользователя, который запустил стенд.'
  fi

  local scope group current_group events
  scope=$(lab_wsl_scope_name)
  group=$(systemctl --user show --property=ControlGroup --value "$scope")
  [[ -n "$group" ]] || return 0
  current_group=$(lab_current_cgroup)
  if [[ "$current_group" == "$group" || "$current_group" == "$group/"* ]]; then
    lab_wsl_fail 'Выполните ./stop.sh в другом терминале WSL2.'
  fi
  systemctl --user stop "$scope"
  events="/sys/fs/cgroup$group/cgroup.events"
  if [[ -f "$events" ]] && ! grep -Fxq 'populated 0' "$events" 2>/dev/null && [[ -e "$events" ]]; then
    lab_wsl_fail "В scope $scope ещё работают процессы. PostgreSQL оставлен запущенным."
  fi
}

lab_wsl_exec_panel() {
  local scope=$1
  shift
  local group root probe
  group=$(lab_current_cgroup)
  root="/sys/fs/cgroup$group"
  [[ "$group" == */"$scope" && -w "$root/cgroup.procs" ]] \
    || lab_wsl_fail "systemd не делегировал cgroup для $scope."
  probe=$(mktemp -d -- "$root/.lab-probe.XXXXXX") \
    || lab_wsl_fail "Не удалось создать дочернюю cgroup в $root."
  if [[ ! -w "$probe/cgroup.kill" ]]; then
    rmdir -- "$probe"
    lab_wsl_fail 'WSL2 не предоставляет запись в cgroup.kill. Проверьте обновления WSL и делегирование cgroup v2.'
  fi
  rmdir -- "$probe"
  export LAB_ACP_CGROUP_ROOT="$root"
  exec "$@"
}

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
  set -euo pipefail
  lab_wsl_exec_panel "$@"
fi
