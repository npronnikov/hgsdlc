# Контроль команд и тулов агентов — целевая security-модель

> Задача: обеспечить соответствие требованиям кибербезопасности при запуске coding-agent CLI и command node без ложного ощущения безопасности и без отдельной бизнес-логики на каждого агента.

## 0. Ключевой вывод

В HGD есть **два разных класса исполнения**, и для них нужны **разные точки enforcement**:

1. **Coding-agent node**  
   HGD запускает внешний CLI (`codex`, `qwen`, `claude`, `gigacode`) как отдельный процесс и передаёт ему prompt. Дальше CLI сам внутри запускает tool loop, включая shell tool.  
   Следствие: HGD **не видит внутренние tool calls** агента и не может корректно валидировать их через `ProcessExecutionPort`.

2. **Command node**  
   HGD сам знает точную команду до запуска и сам вызывает процесс.  
   Следствие: здесь `ProcessExecutionPort` — корректная точка policy enforcement.

Из этого следует целевая схема:

- **coding-agent node**: `hooks внутри CLI + OS/container sandbox вокруг CLI`
- **command node**: `PolicyEnforcedProcessAdapter + CommandPolicyEngine`

Это не компромисс, а правильное разделение границ ответственности.

## 1. Почему прежняя схема была некорректной

Наивная идея: обернуть `DefaultProcessExecutionAdapter` и считать, что этим контролируются все команды всех агентов.

Это неверно для coding-agent CLI по архитектурной причине:

```
HGD ─► ProcessBuilder("codex ... prompt")
          │
          ▼
      Codex CLI process
          │
          ├─► internal tool call: Bash(...)
          ├─► internal tool call: apply_patch(...)
          └─► internal tool call: Web / MCP / ...
```

`ProcessExecutionPort` в HGD контролирует только первую стрелку: запуск самого `codex`/`qwen`/`claude` как процесса.  
Он **не контролирует** внутренние вызовы `Bash`, `apply_patch`, `read_file` и других инструментов, которые агентский CLI исполняет уже внутри себя.

Поэтому проверка вида:

- запретить `curl`
- запретить `rm -rf`
- ограничить пути чтения/записи
- аудировать `Bash` tool

не может быть реализована корректно только на уровне Java-адаптера, если речь идёт о coding-agent node.

## 2. Принцип корректной security boundary

Security boundary должна находиться там, где реально происходит опасное действие.

### Для coding-agent node

Опасное действие происходит в двух местах:

1. **На уровне tool lifecycle самого CLI**  
   Здесь возникают `PreToolUse`, `PostToolUse`, `PermissionRequest` и аналогичные события.

2. **На уровне ОС / контейнера**, где процесс CLI пытается:
   - открыть файл
   - выйти в сеть
   - запустить subprocess
   - писать вне workspace

Следовательно, корректная защита для coding-agent node состоит из двух слоёв:

- **семантический слой**: hooks агента
- **жёсткий слой**: sandbox/container

### Для command node

Опасное действие происходит прямо в HGD: команда уже известна до запуска.

Следовательно, корректная защита для command node:

- **policy check в HGD до запуска**
- при необходимости общий sandbox исполнения процесса

## 3. Целевая архитектура по типам нод

### 3.1 Coding-agent node

Для coding-agent node HGD должен делать не “парсинг внутренних команд”, а:

1. Подготовить isolated workspace для запуска агента.
2. Сгенерировать agent-specific config и hooks:
   - `.codex/hooks.json` / `.codex/config.toml`
   - `.qwen/...`
   - `.claude/...`
   - `.gigacode/...`
3. Запустить CLI агента внутри sandbox/container.
4. Собрать stdout/stderr, agent logs и audit artifacts после завершения.

Схема:

```
AiNodeExecutionService
    │
    ▼
ProcessExecutionPort
    │
    ▼
ProcessBuilder("codex ...")
    │
    ▼
Sandbox/container runtime
    │
    ▼
Codex/Qwen/Claude CLI
    │
    ├─► PreToolUse hook
    ├─► PermissionRequest hook
    ├─► PostToolUse hook
    └─► OS restrictions (fs/network/process)
```

### 3.2 Command node

Для command node HGD должен:

1. Получить точную команду.
2. Прогнать её через `CommandPolicyEngine`.
3. При нарушении политики не запускать процесс и писать audit event.
4. При разрешении запускать процесс через `ProcessExecutionPort`.

Схема:

```
CommandNodeExecutionService
    │
    ▼
PolicyEnforcedProcessAdapter
    │
    ├─► allow
    └─► deny + audit
             │
             ▼
      DefaultProcessExecutionAdapter
             │
             ▼
           OS process
```

## 4. Coding-agent node: почему hooks здесь обязательны

Hooks нужны потому, что именно они находятся в правильной точке наблюдения и управления.

Что должен делать hook layer:

- `PreToolUse`
  - deny опасных tool invocations
  - проверять shell-команды по allow/deny policy
  - валидировать пути
  - добавлять context injection с объяснением ограничений среды
  - при поддержке конкретного CLI делать безопасный rewrite input

- `PermissionRequest`
  - централизованно решать, когда агенту запрещено просить эскалацию
  - давать понятную причину отказа

- `PostToolUse`
  - аудит выполненных команд
  - разбор результатов
  - сбор сигналов для observability/self-improvement

Важно: hooks не заменяют sandbox. Они нужны, чтобы:

- остановить опасное действие **до запуска tool**
- дать агенту понятную обратную связь
- зафиксировать событие для аудита

Но если hook был пропущен, некорректно настроен или конкретный tool coverage неполон, реальную защиту должен держать слой ОС.

## 5. Coding-agent node: почему alias `bash` или подмена shell на хосте не годятся

Подходы вида:

- `alias bash=/usr/local/bin/hgd-shell`
- “подсунем shell wrapper через rc-файлы”
- “достаточно изменить PATH на хосте”

не являются корректной security boundary.

Причины:

1. **Alias не работает как механизм принудительного контроля**
   - действует только в интерактивном shell
   - не влияет на `ProcessBuilder`/`execve`
   - легко обходится через абсолютный путь

2. **PATH не гарантирует перехват**
   - процесс может вызвать `/bin/bash` напрямую
   - может использовать `sh`, `zsh`, `python -c`, `node -e` или другой entrypoint

3. **Host-level shell substitution слишком хрупкая**
   - ломает системные ожидания
   - создаёт побочные эффекты для других процессов на машине
   - плохо переносится между dev/staging/prod

Следовательно, правильный способ ограничивать coding-agent CLI:

- не через alias
- не через надежду на host shell
- а через **agent hooks + изолированное runtime-окружение**

## 6. Coding-agent node: OS/container sandbox

Sandbox нужен как hard boundary вокруг всего CLI-процесса.

### Цель sandbox

Даже если агент:

- проигнорировал инструкции,
- попытался обойти hook policy,
- вызвал shell другим способом,
- запустил нестандартный subprocess,

он всё равно не должен физически уметь:

- читать секреты вне разрешённых директорий,
- писать вне workspace,
- ходить в сеть,
- эскалировать привилегии,
- модифицировать системное окружение.

### Минимальный набор ограничений

- отдельный рабочий каталог под run/attempt
- read-only root filesystem
- writable только workspace и нужные temp directories
- `network = none` или жёсткий egress policy
- `no-new-privileges`
- `cap_drop = ALL`
- seccomp / AppArmor / SELinux / аналогичная изоляция
- ограниченный набор environment variables

### Варианты исполнения

#### Уровень A — dev sandbox

Для локальной разработки достаточно лёгкого process wrapper вокруг CLI:

- отдельный temp/workspace
- урезанный env
- ограниченный `PATH`
- при возможности firejail / bubblewrap / sandbox-exec / аналог

Это удобно для быстрой обратной связи, но не является максимальной защитой.

#### Уровень B — team/staging sandbox

- запуск каждого coding-agent CLI в отдельном контейнере
- bind mount только нужного workspace
- `network_mode: none`
- read-only rootfs
- ограниченные tmp volumes

#### Уровень C — production sandbox

- отдельный container runtime policy profile
- seccomp allowlist
- LSM policy (AppArmor/SELinux)
- явные writable mounts
- запрет на доступ к host secrets и системным сокетам

### Пример Docker-профиля

```yaml
security_opt:
  - no-new-privileges:true
  - seccomp:hgd-agent-seccomp.json
cap_drop:
  - ALL
network_mode: none
read_only: true
volumes:
  - type: bind
    source: /workspaces/${runId}
    target: /workspace
    read_only: false
  - type: tmpfs
    target: /tmp
```

Этот слой не знает про смысл команды, но гарантирует, что последствия ограничены на уровне ОС.

## 7. Command node: `PolicyEnforcedProcessAdapter`

Для command node предыдущая идея остаётся правильной.

### `CommandPolicyEngine`

Проверяет:

- allowlist команд
- deny-patterns
- доступные path prefixes
- запрещённые path prefixes
- при необходимости режимы сети/эскалации

Пример:

```java
@Component
public class CommandPolicyEngine {

    private final AgentPolicyProperties props;

    public PolicyVerdict check(List<String> command, Path workspaceRoot) {
        String firstCmd = extractFirstCommand(command);
        if (!props.getAllowedCommands().contains(firstCmd)) {
            return PolicyVerdict.deny("command not in allowlist: " + firstCmd);
        }
        for (Path path : extractPaths(command)) {
            if (!isPathAllowed(path, workspaceRoot, props)) {
                return PolicyVerdict.deny("path outside workspace: " + path);
            }
        }
        return PolicyVerdict.allow();
    }
}
```

### `PolicyEnforcedProcessAdapter`

```java
public class PolicyEnforcedProcessAdapter implements ProcessExecutionPort {

    private final ProcessExecutionPort delegate;
    private final CommandPolicyEngine policy;
    private final AuditEventPort audit;

    @Override
    public ProcessExecutionResult execute(ProcessExecutionRequest request) throws IOException {
        PolicyVerdict verdict = policy.check(request.command(), request.workingDirectory().toPath());
        if (verdict.isDenied()) {
            audit.append(AuditEvent.of(
                    "command_blocked",
                    ActorType.SYSTEM,
                    Map.of("command", request.command(), "reason", verdict.getReason())
            ));
            return new ProcessExecutionResult(126, "", verdict.getReason(), "", "");
        }
        return delegate.execute(request);
    }
}
```

### Почему это корректно

Потому что для command node HGD действительно владеет всей цепочкой:

- строит команду,
- знает аргументы,
- выбирает рабочую директорию,
- сам запускает процесс.

Значит именно здесь можно принимать policy decision до запуска.

## 8. Что должен делать HGD на bootstrap для coding-agent CLI

Перед запуском coding-agent CLI HGD должен:

1. Создать isolated workspace/attempt directory.
2. Записать agent config:
   - hooks
   - settings
   - runtime-specific policy files
3. Ограничить env:
   - только нужные переменные
   - без лишних токенов и host secrets
4. Выбрать sandbox profile по среде:
   - dev
   - staging
   - prod
5. Запустить CLI внутри sandbox.

Это и есть реальная точка интеграции HGD с политикой безопасности coding-agent нод.

## 9. Аудит и observability

Нужно разделять источники событий.

### Для coding-agent node

Источник аудита:

- `PreToolUse denied`
- `PermissionRequest denied`
- `PostToolUse observed`
- sandbox violations / process exit / blocked network/file access

Рекомендуемые event types:

- `agent_tool_blocked`
- `agent_permission_denied`
- `agent_tool_executed`
- `agent_sandbox_violation`

### Для command node

Источник аудита:

- `CommandPolicyEngine` verdict
- результат выполнения процесса

Рекомендуемые event types:

- `command_blocked`
- `command_executed`

### Зачем это нужно

- видеть реальные попытки нарушения политики
- отличать “агент хотел сделать опасное” от “процесс физически не смог”
- строить self-improvement сигналы для правил, prompt templates и node instructions

## 10. Выбор механизма по контексту

| Контекст | Coding-agent node | Command node |
|---|---|---|
| Dev | hooks + лёгкий sandbox | `PolicyEnforcedProcessAdapter` |
| Staging | hooks + container sandbox | `PolicyEnforcedProcessAdapter` + optional sandbox |
| Production | hooks + container/seccomp/LSM sandbox | `PolicyEnforcedProcessAdapter` + hardened runtime |

## 11. Что эта модель НЕ делает

- Не проверяет содержимое создаваемых файлов на уровне semantic policy сама по себе.
- Не предотвращает утечку чувствительных данных в stdout/stderr без отдельной redaction/masking логики.
- Не заменяет human approval для публикации артефактов.
- Не гарантирует абсолютную защиту только одним слоем hooks без sandbox.
- Не делает host-level alias или shell tricks security boundary.

## 12. Итого

Корректная модель для HGD не “один adapter на всё”, а **две разные точки enforcement**:

- **coding-agent node**  
  `hooks внутри CLI + OS/container sandbox вокруг CLI`

- **command node**  
  `PolicyEnforcedProcessAdapter + CommandPolicyEngine`

Почему это корректно:

- для coding-agent node dangerous action возникает **внутри black-box CLI**, поэтому policy должна жить либо в lifecycle hooks этого CLI, либо ниже, на уровне ОС;
- для command node dangerous action возникает **в HGD до запуска процесса**, поэтому policy должна жить в `ProcessExecutionPort`.

Именно такое разделение даёт реальную безопасность без ложного ощущения, что HGD якобы контролирует внутренние tool calls внешнего coding-agent CLI.
