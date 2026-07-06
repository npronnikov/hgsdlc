# ACP-миграция: разбор затронутых модулей (impact-анализ текущего кода)

> Связанные документы: [acp-plan.md](acp-plan.md) — implementation plan миграции на ACP; [acp-session-design.md](acp-session-design.md) — дизайн lifecycle процесса/сессии.
> Этот документ — **аудит текущего состояния кода** (грounded в конкретных file:line), составленный до/параллельно с планом выше: что именно сегодня устроено как one-shot subprocess-модель и почему это придётся менять при переходе на ACP. Использовать как чек-лист при ревью `acp-plan.md` на полноту.

## Контекст

Сегодня AI-нода выполняется как **один блокирующий subprocess на node-execution**: `ProcessBuilder` запускается, `waitFor()` блокируется с опросом раз в 5 секунд (в т.ч. для проверки отмены рана), после exit stdout/stderr читаются целиком в память и парсятся. «Сессия» между ходами — это просто `--resume <id>`/`--session-id <id>`, прокидываемый в **новый** процесс при следующем запуске; состояние хранит сам CLI на диске, а не наш процесс.

ACP (Agent Client Protocol) заменяет это на долгоживущий процесс с двусторонним JSON-RPC поверх stdio: `initialize` → `session/new`/`session/load` → `session/prompt` → поток `session/update`-событий → `stopReason`. Это меняет саму модель исполнения с синхронной (spawn-wait-parse) на событийную, и затрагивает существенно больше модулей, чем просто адаптер запуска процесса.

---

## 1. Ядро исполнения — порт запуска и модель сессии

| Функция/класс | Модуль (пакет) | Почему затронет | Как сделать корректно |
|---|---|---|---|
| `ProcessExecutionPort` / `DefaultProcessExecutionAdapter.execute()` | `application.shared.port.out` / `adapters.plugin.shared` | Контракт «spawn → blocking `waitFor` с опросом раз в 5с → читаем файл целиком» — request/response, а не поток. ACP — двусторонний JSON-RPC поверх stdio, живущий дольше одного запроса. | Не переделывать существующий порт — добавить новый `AgentSessionPort` (`connect`, `sendPrompt` → поток событий, `cancel`, `suspend`, `resume`, `kill`) рядом. Старый порт остаётся для command-нод и агентов без ACP. |
| `CodingAgentPort` (abstract) + `ClaudeCodingAgentStrategy`/`QwenCodingAgentStrategy`/... | `application.execution.port.out` / `adapters.plugin.agent` | `materializeWorkspace()`/`resolveLaunchCommand()`/`appendSessionCommand()` строят shell-команду с `--resume <id>`. Для ACP нет «команды» — есть handshake (`initialize` → `session/new` или `session/load` → `session/prompt`). | Ввести capability-флаг на стратегию (`supportsAcp()`), завести параллельную реализацию, не ломая контракт для агентов без ACP. |
| `AiNodeExecutionService.execute()` | `application.execution.service` | Сейчас — один синхронный метод: весь цикл (workspace → process → validate → transition) выполняется inline и возвращает `boolean` в конце. Блокирующий `runProcess()` не совместим с долгоживущей сессией, где ответ агента приходит асинхронными событиями. | Переписать по образцу `HumanApprovalNodeExecutor`: создать pending-execution, вернуть `false` (тик прерывается), а обработку финального `session/update` со `stopReason` вынести в отдельный listener/callback, который сам вызовет `dispatchProcessRunStep()` — механизм резюмирования уже есть и переиспользуется. |
| `RunStepService.processRunStep`/`executeCurrentNode` | `application.execution.service` | Тик-луп (`while (iterations < maxTickIterations)`) ожидает, что каждый `NodeExecutorPort.execute()` либо сразу завершится, либо создаст гейт. Третьего состояния «ждём асинхронное событие от живого ACP-процесса» сегодня нет. | Контракт `boolean execute(...)` менять не нужно — AI-нода становится ещё одним «gate-like» источником `false`. Нужен новый псевдо-статус ноды (например `WAITING_AGENT_EVENT`), отличный от `WAITING_GATE`, чтобы не путать с человеческими гейтами в UI/аудите. |
| `NodeExecutionRouter` | `application.execution.service`/port | Диспетчеризация по `node.kind` не меняется концептуально, но результат AI-ноды не гарантированно финальный в момент вызова. | Изменений в самом роутере не требуется — асинхронность инкапсулируется внутри `AiNodeExecutionService`. |

## 2. Token usage

| Функция/класс | Модуль (пакет) | Почему затронет | Как сделать корректно |
|---|---|---|---|
| `TokenUsageCaptureService.captureAfterAiInvocation()` | `application.execution` | Вызывается 1 раз, **после** exit процесса, читает stdout/stderr целиком в память (`Files.readString`). При ACP нет единого stdout-блока — данные о токенах приходят по частям в потоке JSON-RPC событий (или в финальном `stopReason`-сообщении на каждый `session/prompt`). | Переход на инкрементальный захват: usage вычисляется **на каждый turn**, а не на весь процесс. Агрегация уже частично готова — `TokenUsage.plus()` (`domain.execution.TokenUsage`) умеет суммировать несколько известных источников, это можно переиспользовать для суммирования по ходам. |
| `Claude/Codex/Gigacode/QwenTokenUsageParser` + `TokenUsageParserSupport` | `adapters.plugin.agent.usage` | Парсеры построены на «построчный JSON-parse сырого stdout». Формат ACP-событий другой (JSON-RPC конверт, а не построчный NDJSON CLI-вывод). | Добавить ACP-специфичный парсер (или адаптер над `AgentTokenUsageParseRequest`), который читает usage из структурированных `session/update`/финальных сообщений напрямую из объекта, а не из текстового stdout. |
| `NodeExecutionEntity.tokenUsageJson` / `RunEntity.tokenUsageJson` | `domain.execution` | Схема хранения (per-node + run-агрегат) не завязана на процесс-модель — не меняется. | Без изменений; меняется только **момент** и **источник** записи, не сама схема. |

## 3. Логирование и аудит

| Функция/класс | Модуль (пакет) | Почему затронет | Как сделать корректно |
|---|---|---|---|
| `agent.stdout.log`/`agent.stderr.log` (запись через `pb.redirectOutput/Error`) | `adapters.plugin.shared.DefaultProcessExecutionAdapter` | Файлы пишутся ОС через `ProcessBuilder`-редирект автоматически и читаются целиком после exit. ACP-клиент получает данные как JSON-RPC сообщения в коде, а не как байты в файл. | ACP-клиент должен сам писать append-only транскрипт-файл на диск (тот же путь/формат, что и сегодня), чтобы не ломать нижестоящий контракт (`NodeLogService`, offset-пагинация, фронтенд-поллинг). Самый дешёвый путь совместимости. |
| `NodeLogService.readAiNodeLog()` + `Claude/Codex/Gigacode/QwenAgentLogParser` | `application.execution.service` | Парсеры сегодня форматируют «сырые JSON-строки CLI-вывода» под UI. Формат сообщений ACP другой (по протоколу, не по соглашению конкретного CLI). | Написать ACP-log-parser, транслирующий `session/update` события (agent_message_chunk, tool_call, plan) в тот же UI-формат, что выдают текущие парсеры — тогда `NodeDetailPanel.jsx` не потребует изменений. |
| `AuditTxService.appendAudit()` + `ExecutionTraceBuilder` + `AuditEvent` | `application.execution` | Событий `agent_invocation_started`/`agent_invocation_finished` (привязаны к запуску/exit процесса) недостаточно — при живой сессии внутри одного `run` есть смысл различать «сессия открыта», «ход начат/завершён», «сессия приостановлена/убита на гейте», «сессия восстановлена». | Добавить новые типы событий (`agent_session_started`, `agent_session_suspended`, `agent_session_resumed`, `agent_turn_finished`) — расширение, а не поломка; старые типы остаются для обратной совместимости отчётности. |
| `RuntimeController` `GET /runs/{id}/nodes/{id}/log?offset=` | `adapters.rest.runtime` | Контракт offset-based чтения файла не завязан на процесс-модель напрямую. | Не меняется, если ACP-клиент продолжает писать транскрипт-файл. Отдельный апгрейд — WebSocket/SSE для честного стриминга — опционален, инфраструктуры для этого в проекте сегодня нет вообще. |

## 4. Workspace: quarantine / checkpoint / артефакты / step-summary

| Функция/класс | Модуль (пакет) | Почему затронет | Как сделать корректно |
|---|---|---|---|
| `AgentWorkspaceQuarantineService.quarantineCurrentAgentWorkspace()`/`restoreForPublish()` | `application.execution.support` | Манифест **per-run** (`.hgsdlc/quarantine/quarantine.json`), но `quarantine`/`restore` вызываются вокруг **каждого** node-execution (quarantine в начале `AiNodeExecutionService.execute`, restore в `finally`). Git-операции (`git rm --cached` и т.п.) не безопасны при параллельном доступе. Если сессия живёт поперёк нескольких node-execution (или переживает паузу на гейте), граница «restore сразу после exit» становится неверной. | Сдвинуть границу quarantine/restore с «на node-execution» на «на ACP-сессию» (на весь run или на непрерывный отрезок между suspend/kill). Добавить блокировку (mutex/lock per project root) — git-операции не concurrency-safe. |
| `CheckpointService.takePreAttemptCheckpoint()` | `application.execution.support` | `git write-tree`/`commit-tree`/`update-ref` эксклюзивны на `.git`; ref формата `refs/hgsdlc/checkpoints/<run>/<node>/base` **перезаписывается** при повторных попытках той же ноды. Метод предполагает «файловая система тиха прямо сейчас» — верно в one-shot модели, но требует явной синхронизации при живом ACP-процессе рядом. | Гарантировать, что checkpoint берётся строго при отсутствии активной ACP-сессии в этом workspace; для нескольких ходов в рамках одной сессии — checkpoint перед каждым `session/prompt`, а не только перед первым. |
| `NodeExecutionSupportService`/`ArtifactMaterializer` (`snapshotMutations`, `snapshotGlobProducedArtifacts`, `snapshotExplicitProducedArtifacts`, `validateNodeOutputs`) | `application.execution.service` / `application.execution.support` | Все snapshot'ы — «точка-во-времени» до старта и после exit процесса. Если ACP-процесс не эксклюзивно завершается между snapshot'ами (пауза/резюм посреди хода), «before/after» перестаёт быть надёжной парой. | Привязать snapshot к границе **хода** (`session/prompt` → ответ), а не к границе процесса — единственный способ сохранить текущую семантику диффа артефактов при многоходовой сессии. |
| `StepSummaryService.extractStepSummary()`/`validateStepSummaryOrThrow()` | `application.execution.support` | Ожидает файл `step-summary.json` в `attempt-N/` (либо fallback — маркер `STEP_SUMMARY:` в stdout), проверяется **после** exit. При ACP нет «stdout» как такового. | Проще всего сохранить контракт «агент сам пишет `step-summary.json` на диск» — ACP этому не мешает, тогда `StepSummaryService` не меняется вообще. Fallback — парсинг JSON-блока из финального ACP-сообщения вместо stdout-маркера. |
| `RunArtifactCarryForwardService.carryForwardRunScopedProducedArtifacts()` | `application.execution.support` | Копирует артефакты из директории предыдущей попытки, предполагая, что тот процесс уже полностью завершился и файлы стабильны. | Не меняется по сути, если границы node-execution (папка `attempt-N`) по-прежнему финализируются перед началом следующей — это должно оставаться инвариантом даже при переиспользовании живой ACP-сессии между нодами. |

## 5. Гейты, сессии, ретраи, отмена

| Функция/класс | Модуль (пакет) | Почему затронет | Как сделать корректно |
|---|---|---|---|
| `RunGateOrchestrationService`/`GateTxService`/`HumanApprovalNodeExecutor`/`HumanInputNodeExecutor` | `application.execution.service` / `adapters.plugin.executor` | **Важный факт**: сегодня агент-процесс ВСЕГДА полностью завершается до того, как ран доходит до гейта — гейт не может открыться, пока процесс жив. Сценарий «убивать процесс, ждущий на гейте» сегодня физически не существует — он появится только когда сама AI-нода станет многоходовой/долгоживущей внутри одного запуска. | Добавить хук в точку открытия гейта (`GateTxService.openGate()`): если с этим `run`/`node` ассоциирована живая ACP-сессия — приостановить/убить её и сохранить resume-токен; хук в точку решения гейта (`dispatchProcessRunStep()` уже вызывается) — перед продолжением запросить слот в пуле конкурентности и восстановить сессию. |
| `AiSessionMode`/`ReworkSessionPolicy`/`NodeExecutionEntity.agentSessionId`/`RunEntity.runSessionId` (миграция `046-runtime-ai-sessions.sql`) | `domain.execution` | Поле уже используется как «логический ID сессии», передаваемый через `--resume`. Концептуально то же нужно для ACP (`session/load`), НО скрытое допущение: сегодняшний resume работает, потому что состояние агента хранится на диске самим CLI, а не в процессе — не все ACP-агенты обязательно поддерживают `session/load` после реального убийства процесса. | Не менять схему БД, но завести явный capability-флаг per coding_agent («resume после kill поддерживается / нет»), и не полагаться на «kill+revive» для агентов, где это не гарантировано — иначе теряется история контекста без явной ошибки (тихая деградация). |
| `RevisitOrchestrationService.revisit()` | `application.execution.service` | Сегодня ничего не убивает (убивать нечего). При живых сессиях rework с `keep_changes=false` (откат git) должен согласованно сбрасывать и in-memory контекст живой ACP-сессии, иначе агент будет «помнить» изменения, которых на диске уже нет. | При `keep_changes=false` — обязательный kill живой сессии перед откатом checkpoint'а, независимо от sessionPolicy. |
| `RunStepService.scheduleAutoRetryIfEligible()` | `application.execution.service` | Ретраи сегодня всегда стартуют новый процесс. Логика сама по себе не меняется, но должна идти через новый менеджер сессий/пула, а не напрямую в `ProcessExecutionPort`. | Маршрутизировать ретрай через тот же `AgentSessionPort`/пул, что и обычный запуск. |
| `DefaultProcessExecutionAdapter` (poll-cancel раз в 5с) / `RunStateTxService.cancelRun()` | `adapters.plugin.shared` / `application.execution` | Poll-based отмена (задержка до 5с) достаточна для короткого blocking-вызова. Для долгоживущего резидентного процесса это расточительно и медленно реагирует. Явного API «убить конкретную ноду/процесс» сегодня нет вообще. | Перейти на push-based отмену: JSON-RPC `session/cancel` + принудительный kill процесса по явному сигналу. Добавить admin-эндпоинт для принудительного kill зависшей ACP-сессии (сегодня такого нет). |

## 6. Конкурентность — новый компонент (сегодня отсутствует полностью)

**Ключевой факт**: в проекте сейчас **нет никакого ограничения** на число параллельных AI-подпроцессов — `RuntimeCommandService.dispatchProcessRunStep()`/`dispatchStartRun()` отправляют задачи в Spring `TaskExecutor` без явного bean-конфига (по умолчанию — неограниченный `SimpleAsyncTaskExecutor`). Каждый `processRunStep()` синхронно блокируется на подпроцессе, но количество одновременных ранов ничем не лимитировано.

| Функция/класс | Модуль (пакет) | Почему затронет | Как сделать корректно |
|---|---|---|---|
| `RuntimeCommandService.dispatchProcessRunStep/dispatchStartRun` + отсутствующий `TaskExecutor`-bean | `application.execution.service` / `bootstrap` | С резидентными ACP-процессами «неограниченный executor» превращается из терпимого решения в риск неконтролируемого роста памяти/CPU (процессы держат состояние, а не просто ждут exit). | Явно завести `ThreadPoolTaskExecutor`-bean (`bootstrap`) + новый application-сервис `AgentSessionPool`/`AgentConcurrencyGate` с семафором на N слотов, интегрированный с хуками suspend/resume из п.5 (гейты) и с ретраями. Полностью новый компонент, а не рефакторинг существующего. |

## 7. Настройки

| Функция/класс | Модуль (пакет) | Почему затронет | Как сделать корректно |
|---|---|---|---|
| `SettingsService`/`SystemSettingStore` (`runtime.agent_launch_command.*`, `runtime.agent_init_command.*`, `runtime.ai_timeout_seconds`, `runtime.agent_login_shell_enabled`) | `application.settings` | Модель настроек — «шаблон shell-команды с плейсхолдерами {{PROMPT_FILE}}/{{PROJECT_ROOT}}/{{MODEL}}». Для ACP неприменимо: нет «промпт-файла», подставляемого в командную строку — промпт уходит через `session/prompt` уже после хендшейка. Настройки глобальные на весь деплой, не per-run. | Завести отдельный набор ключей на агента с ACP-режимом (например `runtime.agent_acp_enabled.{agent}`, `runtime.agent_acp_command.{agent}` — команда запуска сервера, без промпт-плейсхолдеров) и capability-переключатель, не трогая существующие ключи для агентов без ACP. |
| `SettingsController` (`PUT /api/settings/runtime`) + `Settings.jsx` | `adapters.rest.settings` / `frontend/src/pages` | Текущий REST-контракт (`RuntimeSettingsResponse`) и UI не содержат полей под ACP-режим. | Расширить record и форму новыми полями (аддитивно, без слома существующих клиентов). |

## 8. Benchmark — хорошая новость

`BenchmarkService` (`application.benchmark`) **не запускает агента напрямую и не парсит stdout** — он лишь опрашивает статус двух `RunEntity` и в момент `WAITING_GATE` считает git-diff по финальному состоянию воркспейсов обоих ранов. Структурно ACP-миграция его не задевает — единственный практический риск: два плеча бенчмарка теперь параллельно занимают 2 слота в новом пуле конкурентности (п.6), это нужно учесть при сайзинге пула, иначе бенчмарки могут взаимно голодать.

## 9. REST / Frontend поверхности

`RunDetailView.jsx` и `NodeDetailPanel.jsx` (`frontend/src/components/run`) сегодня уже построены на поллинге (2 секунды, offset-based для логов, cursor-based для аудита) — фронтенд **уже толерантен** к асинхронности. Если backend продолжит эмулировать «файл лога + оффсет» и «финальный step-summary», видимых изменений во фронтенде можно избежать вовсе. Настоящий апгрейд (потоковый вывод токенов по мере генерации, нативные permission-запросы вместо гейтов задним числом) потребует WebSocket/SSE — инфраструктуры для этого в проекте сегодня нет ни на бэкенде, ни на фронтенде, это отдельный крупный кусок работы, а не побочный эффект миграции.

## 10. Что не потребует изменений

- Схема `NodeExecutionEntity`/`RunEntity` для сессий (`agent_session_id`, `run_session_id`, `ai_session_mode`) — уже готова под концепцию логического session id.
- Формат аудит-лога как таковой (`AuditEventEntity`, `sequenceNo`-пагинация) — событийная модель, не завязанная на процесс.
- Контракт `NodeExecutorPort.execute(...) -> boolean` в `RunStepService`/`NodeExecutionRouter`.
- Gate REST API (`/gates/{id}/approve|submit-input|request-rework`) и вся логика решений — не завязаны на наличие живого процесса.

## 11. Новая миграция БД

Текущий максимум — `069-team-default-flag.sql`. Понадобится минимум одна новая миграция (`070-...`), регистрируемая в `db.changelog-master.yaml`, для полей вроде `agent_process_state` (ALIVE/SUSPENDED/KILLED) и/или `acp_resume_token` на `NodeExecutionEntity`/`RunEntity`, если решено не переиспользовать существующий `agent_session_id` "as is".

---

## Главный вывод

Миграция на ACP — это не замена одного адаптера, а появление нового измерения состояния («живой процесс между ходами и вокруг гейтов»), которого сегодня в системе нет ни на одном уровне — ни в `RunStepService`, ни в артефактах, ни в конкурентности. Самая большая скрытая работа — не сам ACP-клиент, а перенос границ «снапшот/чекпоинт/quarantine/лог» с «на node-execution» на «на ход внутри сессии», плюс создание с нуля компонента управления конкурентностью, которого сейчас нет вообще.
