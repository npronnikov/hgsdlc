# Функциональность: Runtime — выполнение задач

## Что это

Runtime — ядро системы. Управляет полным жизненным циклом задачи от создания до публикации: запускает кодинг-агента, обрабатывает гейты, записывает аудит, публикует результат в git.

## Жизненный цикл Run

```
CREATED → RUNNING → (цикл по нодам) → WAITING_GATE → RUNNING → ... → WAITING_PUBLISH → COMPLETED
                                                                    ↘ FAILED
                                                                    ↘ CANCELLED
```

| Статус | Описание |
|---|---|
| CREATED | Run создан, ещё не стартовал |
| RUNNING | Выполняется цикл нод |
| WAITING_GATE | Ожидает действия пользователя на гейте |
| WAITING_PUBLISH | Завершён, ожидает публикации в git |
| PUBLISH_FAILED | Ошибка при публикации (retry возможен) |
| COMPLETED | Успешно завершён и опубликован |
| FAILED | Завершён с ошибкой |
| CANCELLED | Отменён пользователем |

## Пользовательские сценарии

### Мониторинг Run

- Страница `RunConsole.jsx` показывает список Run с polling (~3 сек для активных)
- Для каждого Run: статус, текущая нода, artifact versions, аудит-лог
- Пользователь видит stdout/stderr агента через `GET /api/runs/{id}/nodes/{nodeId}/log`
- Audit log с фильтрацией по типу события, ноде, актору

### Управление Run

- **Отмена (Cancel)**: `POST /api/runs/{id}/cancel` — переводит в CANCELLED, прерывает текущий subprocess
- **Retry**: `POST /api/runs/{id}/retry` — доступен при `FAILED` с кодами `NODE_VALIDATION_FAILED`, `AGENT_EXECUTION_FAILED`, `AGENT_SESSION_RESUME_FAILED`; сначала откатывает workspace к `pre_attempt_sha` последней failed AI-ноды, затем создаёт новый attempt на той же ноде
- **Resume**: `POST /api/runs/{id}/resume` — ручное возобновление зависшего Run
- **Retry Publish**: `POST /api/runs/{id}/publish/retry` — повторная попытка публикации при PUBLISH_FAILED

### Работа с гейтами

- **Inbox гейтов** (`GatesInbox.jsx`): все открытые гейты пользователя
- **Human Approval** (`GateApproval.jsx`): просмотр git-diff, одобрение или запрос доработки с комментарием и инструкцией
- **Human Input** (`GateInput.jsx`): заполнение артефактов (текстовые файлы, редактируемые в браузере)
- **Gate Chat** (`/api/gates/{id}/ask`): AI-ответы на вопросы по текущему diff

### Rework (доработка)

При `request-rework` на human_approval-гейте:
- `instruction` — текстовая инструкция что переделать
- `keep_changes` — оставить текущие изменения кода (true) или откатить к checkpoint (false)
- `session_policy` — `new_session` или `resume_previous_session` (использовать сессию агента из предыдущей попытки)

## Артефакты

Артефакты — файлы, создаваемые или изменяемые в ходе выполнения Run.

| Тип (ArtifactKind) | Описание |
|---|---|
| PRODUCED | Файл, явно объявленный нодой как produced_artifact |
| MUTATION | Файл, изменённый агентом (expected_mutations) |
| HUMAN_INPUT | Файл, заполненный пользователем на human_input-гейте |

| Scope | Описание |
|---|---|
| PROJECT | Файл в корне рабочего пространства проекта |
| RUN | Файл в `.hgsdlc/` директории Run (метаданные, промпты, логи) |

## Аудит

Каждое значимое действие фиксируется как `AuditEventEntity` с:
- `sequence_no` — монотонный счётчик в рамках Run
- `event_type` — тип события (agent_invocation_started, gate_opened, transition_applied, и др.)
- `actor_type` — SYSTEM, AGENT, USER
- `payload_json` — детали события

Ключевые типы событий: `prompt_package_built`, `agent_invocation_started`, `agent_invocation_finished`, `gate_opened`, `gate_approved`, `gate_rework_requested`, `transition_applied`, `run_completed`, `run_failed`.

## Публикация результата

После terminal-ноды (если Run завершился успешно):

1. `git add -A && git commit` в workspace с шаблонным сообщением
2. `git push origin <work_branch>` в remote-репозиторий проекта
3. Если `publish_mode=pr`: создаётся Pull Request через HTTP API (GitHub/GitLab)
4. Статус публикации: push_status, pr_status обновляются независимо

При `publish_mode=local` — только коммит в workspace без push.

## AI Session Modes

- **isolated_attempt_sessions** (по умолчанию): каждая попытка выполнения ai-ноды запускает агента с новой сессией
- **shared_run_session**: все ai-ноды одного Run разделяют одну сессию агента — агент "помнит" предыдущий контекст

Примечание для `coding_agent=codex`:

- `shared_run_session` не поддерживается;
- первый запуск ноды идёт без сохранённого `agent_session_id`;
- `resume_previous_session` без сохранённого id использует временный fallback `codex exec resume --last`.

## Recovery

При рестарте приложения `RuntimeRecoveryInitializer` находит все Run в активных статусах (RUNNING, WAITING_GATE) и вызывает `recoverActiveRuns()`, предотвращая "зависшие" задачи.

## Debug Mode

Run можно запустить с флагом `debug_mode=true`. Такие Run отображаются в специальной странице `FlowDebugger` (`/flow-debug`), которая позволяет наблюдать выполнение в режиме реального времени: граф нод, timeline, информационные вкладки. Debug-раны индексируются отдельно (`idx_runs_flow_debug_created_at`) для быстрой фильтрации по флоу.

## Бизнес-правила

- Run нельзя запустить если `coding_agent` Flow не совпадает с `runtime.coding_agent` в настройках
- `skip_gates=true` на Run позволяет пропустить все гейты (кроме тех с ролью PRODUCT_OWNER) — используется в Benchmark
- `debug_mode=true` помечает Run как отладочный — видимость в FlowDebugger
- Каждый цикл выполнения ограничен 128 итерациями — при превышении Run падает с `RUNTIME_TICK_OVERFLOW`
- После исчерпания auto-retry run остаётся в `FAILED` до ручного retry
- Retry возможен только при ошибках `NODE_VALIDATION_FAILED`, `AGENT_EXECUTION_FAILED` и `AGENT_SESSION_RESUME_FAILED`

## Связи с другими функциями

- **Flow** — Run выполняется по снэпшоту конкретной версии Flow
- **Skills/Rules** — подгружаются в workspace перед выполнением ai-ноды
- **Projects** — Run принадлежит проекту, workspace клонируется из репозитория проекта
- **Benchmark** — BenchmarkService создаёт и управляет парой Run (arm A / arm B)
- **Settings** — рабочая директория, кодинг-агент, таймаут берутся из SettingsService
