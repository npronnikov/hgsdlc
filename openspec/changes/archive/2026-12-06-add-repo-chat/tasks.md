# Tasks: add-repo-chat

## Phase 1: Домен и хранение

- [x] T001 — Миграция `137-repo-chats.sql` (`repo_chats`, `repo_chat_messages`, индексы) и регистрация в `db.changelog-master.yaml`
- [x] T002 — JPA-сущности `RepoChatEntity`, `RepoChatMessageEntity`, enum `RepoChatStatus`, `RepoChatMode` (`domain/repochat`)
- [x] T003 — Порты `RepoChatRepository`, `RepoChatMessageRepository` (`application/repochat/port/out`) и JPA-адаптеры (`adapters/persistence/repochat`)

## Phase 2: Git рабочей копии (только чтение)

- [x] T004 — `RepoChatWorkspacePaths`: корень `<workspace_root>/repo-chats/<chatId>`, путь репозитория, защита от выхода за корень
- [x] T005 — `RepoChatGitService`: clone с `http.extraHeader` без сохранения credentials, base sha, `.git/info/exclude`; changes (name-status/numstat/untracked, исключения); diff файла; патч (временный индекс: `read-tree <base>` + `add -A` + возврат служебных путей, затем `diff --cached --binary`) без изменения рабочего индекса
- [x] T006 — Тесты `RepoChatGitService` на локальном bare-репозитории: clone, отсутствие токена в `.git/config`, changes, diff, патч применяется `git apply`, рабочий индекс не меняется

## Phase 3: Агент в песочнице AI-ноды

- [x] T007 — `AcpTurnPolicy.REPO_CHAT`: разрешения и запись как у `AI_NODE`, без `AcpCompletionBarrier`; тесты политики (permission, write внутри/вне cwd); `AI_NODE`/`ASK_AGENT` без изменений
- [x] T008 — Порт `RepoChatAgentPort` и адаптер `RepoChatAcpSessionStore`: материализация agent settings JSON через `RunWorkspaceBootstrap.materializeAgentSettingsJson`, spawn в рабочей копии, слоты, idle-эвикция, cancel, evict, модели
- [x] T009 — `RepoChatTurnService`: занятость чата, сохранение сообщений, режимы План/Правки → политика хода, промпт с историей для холодной сессии, стриминг событий, отмена и ошибки

## Phase 4: Сервис и API

- [x] T010 — `RepoChatService`: создание (права, репозиторий, credentials) + асинхронная подготовка, список, получение, удаление, changes/diff/patch
- [x] T011 — `RepoChatController` (`/api/repo-chats`), DTO, NDJSON-стрим, выгрузка патча; ошибки через `GlobalExceptionHandler`
- [x] T012 — Очистка заброшенных чатов (`RepoChatCleanupJob` со сроком хранения рабочих копий завершённых прогонов)
- [x] T013 — Интеграционные тесты контроллера (MockMvc, H2): права и владелец, валидации, жизненный цикл с подменённым агентом

## Phase 5: Frontend

- [x] T014 — Домен `frontend/src/domains/repo-chat`: api (CRUD, stream, changes, diff, patch), model (типы, редьюсер стрима), hooks
- [x] T015 — `/agent`: стартовое окно создаёт чат; `/agent/:chatId` — переписка, стриминг, стоп, панель изменений, «Скачать патч»; боковая панель чатов
- [x] T016 — i18n RU/EN, routeMeta/assistant screen map, тесты UI и модели

## Phase 6: Проверки и документация

- [x] T017 — `./gradlew test`, `npm test && npm run typecheck && npm run lint && npm run build` (падают 2 теста, падающих и на исходном HEAD: `RuntimeBaselineSnapshotTest`, `FailureSnapshotRetryIntegrationTest`)
- [x] T018 — Раздел в `docs/user-guide` о чате по репозиторию

## Phase 7: Вопросы агента

- [x] T019 — ACP: `AcpUserQuestion`, `AcpTurnListener.onUserQuestion`, асинхронный ответ в `AcpJsonRpcClient`, разбор `qwenInteractionKind = user_question` в `AcpClientSideConnection`; тесты (ответ, пропуск, прежнее поведение без слушателя)
- [x] T020 — Чат: событие `question`/`question_answered`, `POST /questions/{id}/answer`, `awaiting_answer`, тайм-аут 30 минут, запись вопроса и ответа в историю; интеграционный тест
- [x] T021 — UI: карточка вопроса (варианты, мультивыбор, свой ответ, «Пропустить»), значок ожидания в списке чатов; тесты
- [x] T022 — `AcpTurnPolicy.REPO_CHAT_PLAN`: инструменты только для чтения разрешены, остальные отклоняются вариантом reject (вместо отмены хода)
- [x] T023 — `guardedPath`: канонический путь корня (macOS `/private/tmp`) принимается; тест
