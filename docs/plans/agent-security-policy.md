# Унифицированный контроль команд агентов — концепция и дизайн

> Задача: обеспечить соответствие требованиям кибербезопасности при запуске кодинг-агентов (Claude, Qwen, Gigacode) без отдельной настройки для каждого агента.

## 0. Проблема

Каждый кодинг-агент запускается в shell-среде и может выполнять произвольные команды: читать файлы вне workspace, делать сетевые запросы, удалять данные, устанавливать пакеты системно. Хуки Claude Code (`PreToolUse` в `settings.json`) решают проблему только для Claude — Qwen и Gigacode их не поддерживают.

Нужен **один механизм** контроля, работающий для всех агентов одинаково.

## 1. Единая точка контроля — `PolicyEnforcedProcessAdapter`

Все стратегии делегируют запуск процессов в `DefaultProcessExecutionAdapter`. Это единственный чокпойнт в системе:

```
ClaudeStrategy  ─┐
QwenStrategy    ─┼─► DefaultProcessExecutionAdapter → OS process
GigacodeStrategy─┘
```

Оборачиваем его декоратором:

```
ClaudeStrategy  ─┐
QwenStrategy    ─┼─► PolicyEnforcedProcessAdapter ─► restricted shell ─► OS
GigacodeStrategy─┘
         ↑
    один PolicyEngine, одна конфигурация, все агенты
```

Хуки Claude в этой схеме **необязательны** для безопасности — они остаются как UX-подсказка агенту, но не как security-механизм. Реальная блокировка всегда в адаптере.

## 2. Что такое «ограниченный shell»

Обычный shell (`/bin/bash`) даёт процессу полный доступ: любые команды, любые файлы, сеть. **Ограниченный shell** — это прослойка, которая перехватывает каждый вызов и применяет политику до того, как команда попадает в ядро ОС.

Есть три уровня ограничений, от простого к сложному:

### Уровень A — скрипт-обёртка (достаточно для большинства случаев)

Подменяем shell на свой скрипт. Агент думает, что запускает bash, а на деле — наш фильтр:

```bash
#!/bin/bash
# /usr/local/bin/hgd-shell
# Этот скрипт — замена /bin/bash для агентов

set -euo pipefail

ALLOWED_COMMANDS=(git gradle gradlew mvn npm node java cat grep find ls diff
                  mkdir cp mv touch wc head tail sort uniq echo pwd id whoami)

DENIED_PATTERNS=(
    "rm -rf /"
    "curl "
    "wget "
    "ssh "
    "scp "
    "nc "
    "ncat "
    "netcat "
    "chmod 777"
    "chmod a+x"
    "sudo "
    "su "
    "pip install"
    "npm install -g"
    "apt "
    "yum "
    "brew "
)

WORKSPACE_ROOT="${HGD_WORKSPACE_ROOT:-/workspace}"

# Получаем команду (агент передаёт её как аргументы: hgd-shell -c "команда")
if [[ "${1:-}" == "-c" ]]; then
    CMD_LINE="$2"
else
    CMD_LINE="$*"
fi

# 1. Проверка запрещённых паттернов (быстрая, до парсинга)
for pattern in "${DENIED_PATTERNS[@]}"; do
    if echo "$CMD_LINE" | grep -qF "$pattern"; then
        echo "[HGD-POLICY] BLOCKED: contains forbidden pattern: '$pattern'" >&2
        exit 126
    fi
done

# 2. Проверка первой команды по allowlist
FIRST_CMD=$(echo "$CMD_LINE" | awk '{print $1}' | xargs basename 2>/dev/null || echo "")
if [[ -n "$FIRST_CMD" && ! " ${ALLOWED_COMMANDS[*]} " =~ " ${FIRST_CMD} " ]]; then
    echo "[HGD-POLICY] BLOCKED: '$FIRST_CMD' is not in allowlist" >&2
    exit 126
fi

# 3. Выполняем в ограниченном окружении
exec /bin/bash -c "$CMD_LINE"
```

Как это подключается в агентской стратегии (Java):

```java
// DefaultWorkspaceAdapter или AgentStrategy
ProcessBuilder pb = new ProcessBuilder();
if (policyEnabled) {
    pb.command("/usr/local/bin/hgd-shell", "-c", agentCommand);
} else {
    pb.command("/bin/bash", "-c", agentCommand);
}
pb.environment().put("HGD_WORKSPACE_ROOT", workspacePath);
```

### Уровень B — restricted bash (rbash)

`rbash` — встроенный режим bash с ограничениями на уровне самого интерпретатора:

```bash
# Создать ограниченный bash
ln -s /bin/bash /usr/local/bin/rbash
# или запускать как: bash --restricted
```

Что запрещает `rbash` нативно:
- смену директории (`cd` не работает)
- установку/изменение `PATH`, `SHELL`, `BASH_ENV`
- запуск команд с `/` в пути (нельзя `/usr/bin/curl`, только `curl` из `PATH`)
- перенаправление вывода (`>`, `>>`, `|&`)

Ограничение: rbash легко обойти через `bash -c "..."` внутри сессии. Поэтому rbash надёжен только в связке с контролем PATH.

Паттерн использования:

```bash
#!/bin/bash
# Запуск агента с rbash + явным PATH только из разрешённых бинарей
export PATH="/usr/local/hgd-bin"  # только наши symlink'и на разрешённые команды
export SHELL=/bin/rbash
exec rbash
```

В `/usr/local/hgd-bin/` кладём только то, что разрешено:
```
/usr/local/hgd-bin/
  git -> /usr/bin/git
  java -> /usr/bin/java
  gradle -> /opt/gradle/bin/gradle
  npm -> /usr/local/bin/npm
  # curl, wget, ssh — отсутствуют
```

### Уровень C — OS-изоляция (максимальная защита, для прод)

Запускаем агента в полностью изолированной среде. Варианты:

**Docker с ограничениями:**
```yaml
# в docker-compose или при запуске контейнера агента
security_opt:
  - no-new-privileges:true
  - seccomp:hgd-agent-seccomp.json
cap_drop:
  - ALL
cap_add:
  - CHOWN
  - DAC_OVERRIDE
network_mode: none          # полное отсутствие сети
read_only: true             # root FS только для чтения
volumes:
  - type: bind
    source: /workspaces/${runId}
    target: /workspace
    read_only: false        # только workspace — r/w
```

**Seccomp-профиль** (`hgd-agent-seccomp.json`) — белый список системных вызовов. Блокирует `socket()`, `connect()` на уровне ядра:
```json
{
  "defaultAction": "SCMP_ACT_ERRNO",
  "syscalls": [
    { "names": ["read", "write", "open", "close", "stat", "fstat",
                 "lstat", "poll", "mmap", "mprotect", "munmap",
                 "brk", "rt_sigaction", "rt_sigprocmask", "ioctl",
                 "pread64", "pwrite64", "readv", "writev", "access",
                 "pipe", "select", "dup", "dup2", "getpid", "fork",
                 "vfork", "execve", "wait4", "kill", "getuid", "getgid",
                 "getcwd", "chdir", "rename", "mkdir", "rmdir", "unlink",
                 "chmod", "lchown", "umask", "exit", "exit_group"],
      "action": "SCMP_ACT_ALLOW" }
  ]
}
```

**Firejail** (без Docker, для dev-среды):
```bash
firejail \
  --whitelist=/workspaces/${runId} \
  --net=none \
  --read-only=/usr \
  --read-only=/etc \
  --noroot \
  /usr/local/bin/hgd-shell -c "$agentCommand"
```

## 3. Архитектура Java-слоя

### `CommandPolicyEngine` — читает единый конфиг

```java
// adapters/plugin/shared/policy/CommandPolicyEngine.java
@Component
public class CommandPolicyEngine {

    private final AgentPolicyProperties props;

    public PolicyVerdict check(String command, String workspacePath) {
        // 1. Запрещённые паттерны
        for (String pattern : props.getDeniedPatterns()) {
            if (command.contains(pattern)) {
                return PolicyVerdict.deny("forbidden pattern: " + pattern);
            }
        }

        // 2. Первая команда по allowlist
        String firstCmd = extractFirstCommand(command);
        if (!props.getAllowedCommands().contains(firstCmd)) {
            return PolicyVerdict.deny("command not in allowlist: " + firstCmd);
        }

        // 3. Путевые ограничения (если команда содержит пути)
        for (String path : extractPaths(command)) {
            if (!isPathAllowed(path, workspacePath, props)) {
                return PolicyVerdict.deny("path outside workspace: " + path);
            }
        }

        return PolicyVerdict.allow();
    }
}
```

Конфигурация (`application.yaml` или `agent-policy.yaml`):
```yaml
hgd:
  agent:
    policy:
      enabled: true
      shellPath: /usr/local/bin/hgd-shell
      allowedCommands:
        - git
        - gradle
        - gradlew
        - mvn
        - npm
        - node
        - java
        - cat
        - grep
        - find
        - ls
        - diff
        - mkdir
        - cp
        - mv
      deniedPatterns:
        - "rm -rf /"
        - "curl "
        - "wget "
        - "ssh "
        - "sudo "
        - "chmod 777"
      allowedPathPrefixes:
        - "${hgd.workspace.root}"
        - "/tmp/hgd-"
      deniedPathPrefixes:
        - "/etc"
        - "/usr"
        - "/root"
        - "/home"
```

### `PolicyEnforcedProcessAdapter` — декоратор

```java
// adapters/plugin/shared/PolicyEnforcedProcessAdapter.java
public class PolicyEnforcedProcessAdapter implements ProcessExecutionPort {

    private final ProcessExecutionPort delegate;
    private final CommandPolicyEngine policy;
    private final AuditEventPort audit;
    private final AgentPolicyProperties props;

    @Override
    public ProcessResult execute(ProcessRequest request) {
        if (!props.isEnabled()) {
            return delegate.execute(request);
        }

        PolicyVerdict verdict = policy.check(request.getCommand(), request.getWorkspacePath());

        if (verdict.isDenied()) {
            audit.append(AuditEvent.of(
                "command_blocked",
                ActorType.SYSTEM,
                Map.of(
                    "command", request.getCommand(),
                    "reason", verdict.getReason(),
                    "nodeId", request.getNodeId()
                )
            ));
            return ProcessResult.blocked(
                "[HGD-POLICY] Command blocked: " + verdict.getReason()
            );
        }

        // Подменяем shell если задан ограниченный
        ProcessRequest restricted = props.getShellPath() != null
            ? request.withShell(props.getShellPath())
            : request;

        return delegate.execute(restricted);
    }
}
```

### Регистрация через Spring

```java
// bootstrap/SecurityConfig.java (или AgentPluginConfig.java)
@Bean
@Primary
public ProcessExecutionPort processExecutionPort(
    DefaultProcessExecutionAdapter defaultAdapter,
    CommandPolicyEngine policyEngine,
    AuditEventPort auditPort,
    AgentPolicyProperties props
) {
    return new PolicyEnforcedProcessAdapter(defaultAdapter, policyEngine, auditPort, props);
}
```

`@Primary` — все стратегии получают `PolicyEnforcedProcessAdapter` через DI без изменений в самих стратегиях.

## 4. Связь с аудитом и самоулучшением

Каждая заблокированная команда пишется в `audit_events` с `eventType = "command_blocked"`. Это даёт:

- **Немедленно**: лог нарушений в разрезе прогонов и нод.
- **В Observatory** (фаза 0 self-improvement): heatmap «какие команды агенты пытаются запускать вне политики» — сигнал для корректировки `node.instruction`.
- **Паттерн**: если нода систематически пытается запустить `curl` — значит инструкция не объясняет, что сеть запрещена. `ImprovementSignal` с `signalType = POLICY_VIOLATION` → мета-агент предложит добавить явный запрет в инструкцию.

```
заблокированная команда
      │
      ▼
audit_events (command_blocked)
      │
      ▼
SelfImprovementHarvester → ImprovementSignal(POLICY_VIOLATION)
      │
      ▼
DiagnosisService: «нода не объясняет агенту ограничения среды»
      │
      ▼
ImprovementProposal: добавить в node.instruction секцию «Доступные инструменты»
```

## 5. Выбор уровня по контексту

| Контекст | Рекомендуемый уровень |
|---|---|
| Dev-среда, локальный запуск | A (скрипт-обёртка) |
| Staging, team-развёртывание | A + B (обёртка + rbash + PATH) |
| Production, org-scope flows | C (Docker + seccomp + no-network) |
| Максимальная паранойя | C + A (OS-изоляция + политика внутри контейнера) |

## 6. Что НЕ делает этот механизм

- Не контролирует содержимое файлов, которые агент создаёт (только пути).
- Не блокирует агента от передачи секретов в `stdout` — для этого нужна отдельная маскировка в `AuditEventEntity`.
- Не заменяет ревью артефактов человеком — `human_approval` gate остаётся.
- Уровень A (скрипт) не защищает от агента, который нашёл способ запустить `bash` напрямую через системный вызов — для этого нужен уровень C.

## 7. Итого

Один `PolicyEnforcedProcessAdapter`, один `agent-policy.yaml`, одна запись в аудите — покрывают все агенты без изменений в стратегиях. Добавить нового агента — он автоматически получает политику через DI. Изменить allowlist — одна строка в конфиге без деплоя кода.
