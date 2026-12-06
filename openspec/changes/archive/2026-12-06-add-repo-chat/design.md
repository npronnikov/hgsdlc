# Design: add-repo-chat

## Контекст

- Ассистент (`application/assistant`, `adapters/plugin/assistant/AssistantAcpSessionStore`) уже умеет держать живую ACP-сессию на беседу, стримить ход в NDJSON и отменять его. Рабочий каталог — временная папка, политика хода `ASK_AGENT` (запись и разрешения запрещены).
- AI-нода сценария работает в песочнице из трёх слоёв:
  1. agent settings JSON из настроек рантайма материализуется в рабочий каталог (`RunWorkspaceBootstrap.materializeAgentSettingsJson(codingAgent, root)` — от прогона не зависит): разрешения Claude/Qwen/GigaCode/OpenCode, `sandbox: workspace-write` у Codex и т.д.;
  2. ACP-политика `AI_NODE` в `AcpClientSideConnection`: запросы разрешений агента удовлетворяются вариантом `allow*`;
  3. файловый канал ACP (`fs/read_text_file`, `fs/write_text_file`) проверяет пути через `guardedPath` относительно рабочего каталога (`ACP_PATH_DENIED`).
- Git-операции прогонов (`WorkBranchService`, `RunGitReviewCore`) принимают `RunEntity` и пишут логи в каталоги прогона. Не зависят от прогона: `ScmGitAuthService.applyHttpAuth`, `ProcessExecutionPort` (с `runId = null`), `AcpProcessLauncher.start`, `AcpClientSideConnection`, `AcpProcessManager` (слоты), `ScmProviderConfigService`, `ProjectRepositoryRefRepository`.

## Решения

### 1. Отдельный модуль, а не «синтетический прогон»

Чат не создаёт `RunEntity`: иначе он попал бы в список прогонов, аналитику и state machine прогона. Модуль `repochat` с собственным `RepoChatGitService` повторяет нужные read-only команды (clone, diff/status, патч) поверх `ProcessExecutionPort` и `ScmGitAuthService`, с теми же флагами, что `RunGitReviewCore` (`--find-renames`, untracked через `ls-files --others --exclude-standard`, исключение `.hgsdlc`). Записывающих git-операций (commit, push, PR) в модуле нет.

### 2. Песочница агента = песочница AI-ноды

Чат не вводит собственной модели прав — он применяет ту же, что AI-нода:

- перед стартом процесса в рабочую копию материализуется agent settings JSON рантайма через `RunWorkspaceBootstrap.materializeAgentSettingsJson(codingAgent, repoRoot)`;
- режим **«Правки»** выполняет ход с `AcpTurnPolicy.AI_NODE`-эквивалентной выдачей разрешений и `guardedPath` относительно рабочей копии. Барьер завершения дочерних задач AI-ноды (`AcpCompletionBarrier`) к чату не применяется: для этого добавляется политика `AcpTurnPolicy.REPO_CHAT`, которая в `handlePermission`/`handleWriteTextFile` ведёт себя как `AI_NODE`, а в `prompt` не создаёт барьер. Поведение `AI_NODE` и `ASK_AGENT` не меняется;
- режим **«План»** использует `AcpTurnPolicy.REPO_CHAT_PLAN`: запись через ACP запрещена, разрешаются только инструменты без побочных эффектов (ACP kind `read`/`search`/`think`/`fetch`), остальные отклоняются вариантом `reject`. Отказ `cancelled` (как у `ASK_AGENT`) qwen-code трактует как отмену хода пользователем и завершает ход;
- процесс запускается тем же `AcpProcessLauncher` с той же launch-командой агента, что и для прогонов.

Если в будущем песочница AI-ноды усилится (контейнер, bubblewrap), чат должен получить её через тот же путь запуска — это фиксируется требованием спецификации «та же песочница, что AI-нода».

### 3. Учётные данные SCM

Токен провайдера передаётся в `git clone` только через `-c http.extraHeader` (как в прогонах) и не записывается в `.git/config` рабочей копии. После clone `origin` указывает на URL без credentials; процесс агента не получает токен в окружении. Агент не может опубликовать изменения от имени платформы.

### 4. Хранение

Миграция `137-repo-chats.sql`:

- `repo_chats`: `id`, `owner_user_id`, `project_id`, `repository_alias`, `repo_url`, `base_branch`, `base_head_sha`, `status` (`PREPARING`/`READY`/`FAILED`/`CLOSED`), `error_message`, `title`, `created_at`, `updated_at`, `deleted_at`.
- `repo_chat_messages`: `id`, `chat_id`, `role` (`USER`/`AGENT`), `mode` (`PLAN`/`EDIT`), `content` (TEXT), `error_flag`, `created_at`; индекс `(chat_id, created_at)`.

`repo_url` и `base_branch` копируются в чат при создании: правка настроек проекта не меняет открытый чат.

### 5. Рабочая копия

- Путь: `<runtime.workspace_root>/repo-chats/<chatId>/<alias>`; каталог `<chatId>` целиком принадлежит чату.
- Создание: `git clone --branch <base> --single-branch <url>`; для HTTPS — проверка `validateGitCredentials` и `http.extraHeader`; `base_head_sha` = `HEAD` после clone; `.hgsdlc` добавляется в `.git/info/exclude`; материализуется agent settings JSON (сам файл исключается из изменений и патча).
- Клонирование асинхронное: чат создаётся в `PREPARING`, клиент опрашивает `GET /repo-chats/{id}` до `READY`/`FAILED`. Таймаут — общий git-таймаут рантайма.
- Удаление чата — мягкое (`deleted_at`), процесс агента останавливается, каталог удаляется. Плановая очистка (`RepoChatCleanupJob`, раз в час): чаты без активности дольше `workspace_retention_days_terminal` получают `CLOSED`, процесс агента останавливается, каталоги удаляются.

### 6. ACP-сессия

- `RepoChatAcpSessionStore` — по образцу `AssistantAcpSessionStore`, `cwd` = рабочая копия, без skills ассистента. Ключ — `chatId`. Ёмкость — `AcpProcessManager.acquireAssistantSlot`, idle-эвикция — общий idle-таймаут ассистента.
- Холодная сессия получает в промпт последние N сообщений истории, как `AssistantChatService.buildPromptWithHistory`.
- Один ход на чат; повторный ход во время активного → `409 REPO_CHAT_BUSY`.
- Ход не привязан к HTTP-соединению: он выполняется в собственном пуле потоков `RepoChatTurnService` (не в общем executor рантайма), события копятся в `RepoChatLiveTurn`. Стрим клиента — лишь подписка: повтор накопленных событий, затем живые. Отключение клиента снимает подписку, агент продолжает работу; прерывает ход только `POST /cancel`. Ответ сохраняется в историю до терминального события, поэтому клиент после `done` видит его при перечитывании.
- `GET /repo-chats[/{id}]` отдаёт `turn_active`; клиент при открытии чата с идущим ходом и при обрыве стрима без терминала подключается через `/turn/attach`.

### 6a. Вопросы агента

- qwen-code отправляет ask_user_question как `session/request_permission`: вопросы в `toolCall._meta.qwenQuestions` (header, question, options[label, description], multiSelect), ответ ожидается в результате как `answers: {"0": "…"}` вместе с выбором варианта `allow_once` («Submit»); отказ — `outcome: cancelled`.
- `AcpTurnListener.onUserQuestion(AcpUserQuestion)` возвращает `CompletionStage` ответа; по умолчанию `null` — тогда запрос решает прежняя политика хода (прогоны не меняются). `AcpJsonRpcClient` поддерживает асинхронный ответ на входящий запрос: поток чтения stdout не блокируется ожиданием человека.
- В чате вопрос публикуется событием `question`, ответ приходит `POST /questions/{questionId}/answer` (`answers` или `skip`), после закрытия — событие `question_answered`. Остановка хода, конец хода и 30 минут без ответа закрывают вопрос отказом. Вопрос и ответ дописываются в текст ответа агента.
- Срок хода чата — `ai_timeout_seconds` (как у AI-ноды) плюс 30 минут на ожидание ответа.
- Ответить можно не на все вопросы: агент получает только заданные ответы.

### 6b. Канонический путь рабочего каталога

`guardedPath` принимает путь, лексически начинающийся с корня или с его канонической формы (`toRealPath`). На macOS `/tmp` — ссылка на `/private/tmp`, и агенты присылают канонические пути; без этого чтение файлов рабочей копии отклонялось `ACP_PATH_DENIED`. Исправление общее для прогонов и чата: симлинки внутри пути по-прежнему не раскрываются.

### 7. API (`/api/repo-chats`)

| Метод | Путь | Назначение |
|---|---|---|
| POST | `/repo-chats` | `{project_id, repository_alias?, base_branch?, title?}` → чат в `PREPARING` |
| GET | `/repo-chats` | чаты текущего пользователя (новые сверху) |
| GET | `/repo-chats/{id}` | чат со статусом |
| DELETE | `/repo-chats/{id}` | удалить чат и рабочую копию |
| GET | `/repo-chats/{id}/messages` | история |
| POST | `/repo-chats/{id}/messages/stream` | `{message, mode: plan\|edit, model?}` → NDJSON `message`/`tool_call`/`done`/`error`/`ping` |
| POST | `/repo-chats/{id}/turn/attach` | NDJSON идущего хода: накопленные события + живые; без хода — `done` с `stop_reason: no_active_turn` |
| POST | `/repo-chats/{id}/questions/{questionId}/answer` | `{answers: {"0": "…"}}` или `{skip: true}` — ответ на вопрос агента |
| POST | `/repo-chats/{id}/cancel` | прервать ход |
| GET | `/repo-chats/models` | каталог моделей кодинг-агента |
| GET | `/repo-chats/{id}/changes` | изменённые файлы относительно `base_head_sha` (включая неотслеживаемые) |
| GET | `/repo-chats/{id}/diff?path=` | unified diff файла |
| GET | `/repo-chats/{id}/patch` | `text/x-diff`, `attachment; filename=<repo>-chat-<id8>.patch`: все изменения относительно `base_head_sha` (временный индекс `GIT_INDEX_FILE`: `read-tree <base>` + `add -A`, служебные пути возвращаются к базе, затем `diff --cached --binary`), применимо `git apply` |

### 8. Права

Создание и любые действия: `AuthorizationService.requireLaunchFromRunConsole(projectId, user)` + владелец чата. Чужие чаты не видны никому, включая администратора.

### 9. Frontend

Новый домен `frontend/src/domains/repo-chat` (`api/model/hooks/ui`). Страница `/agent`:

- без выбранного чата — текущее стартовое окно (проект, репозиторий, ветка, карточки, композер) с режимом «План/Правки» и моделью вместо выбора сценария; «Отправить» создаёт чат, ждёт `READY`, отправляет первое сообщение;
- `/agent/:chatId` — переписка со стримингом, композер, «Стоп», панель «Изменения» (список файлов + diff) и кнопка «Скачать патч»;
- боковая панель — чаты пользователя.

Стриминг — через существующий `streamAssistantChat` из `@shared/api/request`.

## Риски

- **Сила песочницы ограничена песочницей AI-ноды**: процесс агента запускается на хосте, ограничения задают настройки агента и ACP-политика. Чат не хуже и не лучше прогона; усиление — общее отдельное изменение.
- **Диск**: каждый чат — полный клон (`--single-branch`); удаление с чатом и плановая очистка.
- **Дрейф git-логики** между чатом и прогонами — фиксируется тестами на реальном git (`git init --bare` во временной папке).
