# HG SDLC 2.1.0 — примечания к выпуску

## Кратко

HG SDLC 2.1.0 — минорный релиз поверх 2.0.0. В интерфейсе появился
AI-ассистент: окно чата с coding agent на любой странице, с контекстом
открытого экрана и предложениями правок Flow. Добавлены выбор модели
coding agent при запуске, повторный запуск с предзаполнением, раздел
«Состояние сервера» с метриками CPU/RAM и очисткой workspace, страница
отладки Flow и полная русская локализация; исправлена надёжность
публикации, аудита и списков запусков.

Документ описывает изменения между релизом 2.0.0 и состоянием текущей
ветки, подготовленным для `release/release-2.1.0`. Релиз содержит
небольшие несовместимые изменения REST API; перед обновлением
существующей инсталляции выполните отдельную
[инструкцию перехода](./upgrade-2.0.0-to-2.1.0.md).

## Основные возможности

### AI-ассистент

- Плавающая кнопка на каждой авторизованной странице открывает окно
  чата с реальным coding agent через ACP (`runtime.coding_agent`; те же
  агенты, что у запусков). Ответ стримится (NDJSON,
  `POST /api/assistant/conversations/{id}/chat/stream`).
- Ассистент видит контекст открытой страницы — данные запуска, каталог,
  настройки — с маскировкой секретов; несохранённые правки flow editor
  идут блоком FLOW_UNSAVED, 24 skill-подсказки по экранам
  материализуются в workspace агента.
- Диалоги персистентны (пагинация, переименование, удаление, лимит 20
  ASSISTANT-чатов на пользователя) и привязаны к экрану по
  `contextKey`: селектор «Чаты этого экрана» / «Показать все чаты».
- Чат gate влит в окно ассистента: на Run Console и Flow Debug
  gate-чаты входят группой «Run Gates» селектора, закрытый gate —
  read-only; легаси `gate_chat_messages` переносится автоматически
  (PostgreSQL).
- Предложения правок Flow: блок `assistant-proposal` превращается в
  карточку «Принять/Отклонить» и применяется в flow editor как
  несохранённый драфт. Выбор модели на каждый ход —
  `GET /api/assistant/conversations/{id}/chat/models`.

### Выбор модели coding agent при запуске

- В форме запуска (Run Launch) — обязательное поле «Модель
  кодинг-агента» (`run_model`); список моделей реального агента
  подгружается preflight-запросом `POST /api/runs/model-preflight`.
- Замена недоступных моделей AI-нод требует подтверждения (при
  рассинхроне с каталогом — 409 RUN_MODEL_CONFIRMATION_STALE); итог
  фиксируется в `runs.model_resolution_json` и виден в карточке
  (выбранная модель и выполненные замены; строка нод со значениями по
  умолчанию убрана).
- Настройка `runtime.default_coding_model` (страница «Настройки»,
  раздел «Настройки рантайма», поле «Модель по умолчанию»)
  применяется, если `run_model` не выбран явно; автозапуски
  (расписания, внешний API, бенчмарки — 🧪 экспериментальный функционал)
  резолвят неявно.
- При исполнении AI-ноды модель перепроверяется: исчезнувшая даёт
  RUN_MODEL_UNAVAILABLE вместо тихого переключения.

### Повторный запуск с предзаполнением

- Кнопка «Повторить запуск» на карточке терминального запуска (кроме
  debug) открывает форму с параметрами исходника: проект и flow,
  feature request, env, режимы AI-сессии, gate и публикации,
  PR-стратегия, репозитории с ветками, outbound-хуки и модель.
- Параметры фиксируются в `runs.launch_params_json` и отдаются
  эндпоинтом `GET /api/runs/{runId}/launch-params`; запуски до 2.1.0
  восстанавливаются реконструкцией из таблиц выполнения.
- Недоступные проект, flow, хуки или publish mode — частичное
  применение с предупреждениями.

### Состояние сервера: метрики и очистка workspace

- В настройках — раздел «Состояние сервера»: график загрузки CPU/RAM
  (окна 60/15 минут, авто-обновление), форма из шести настроек, журнал
  очистки и кнопка «Очистить сейчас».
- Сэмплер пишет CPU/RAM в `server_metric_samples` каждые
  `runtime.server_metric_interval_seconds` (10 секунд); хранение —
  `runtime.server_metric_retention_days` (7 дней).
- Workspace запусков чистится по `runtime.workspace_cleanup_cron`
  (ежечасно): терминальные — через
  `runtime.workspace_retention_days_terminal` (3 дня), остальные —
  через `runtime.workspace_retention_days_active` (10 дней) без
  активности; при месте меньше `runtime.disk_min_free_gb` (10 ГБ)
  удаляются старейшие. Метаданные `.hgsdlc` не трогаются; удаления
  пишутся в `run_workspace_cleanup_log`.
- Новые эндпоинты (только операторам платформы):
  `GET /api/runtime/server-state/metrics`,
  `GET /api/runtime/workspace-cleanup`,
  `POST /api/runtime/workspace-cleanup/run`.

### Страница отладки Flow

- `/flow-debug`: запуск черновика flow (env-переменные собираются из
  YAML черновика, feature request вводится в окне запуска), список
  отладочных запусков с live-статусом, табы Граф/Код/Gate/Правка
  черновика, execution timeline; контекст — в URL (`?runId=`,
  `?flowId=`).
- Debug-запуск всегда создаётся с publish_mode=branch и веткой
  `debug/<runId>` — их назначает сервер; повторные запуски пушат ветку
  с `--force`.
- «Повторить узел» — только при повторяемых (retryable) кодах ошибок;
  есть «Остановить» и «Восстановить запуск» для crashed.
- Вход — кнопка «Отладочный запуск» в flow editor и строка debug-запуска
  в «Запусках»; маршрут — только ADMIN и FLOW_CONFIGURATOR. Боковое
  меню перегруппировано: блок запуска отделён от блока каталога.

### Русская локализация интерфейса

- Интерфейс переведён на русский во всех доменах frontend (запуски,
  каталог, редактор Flow, настройки, проекты, бенчмарк
  (🧪 экспериментальный функционал), shell). Паритет
  ключей en/ru закреплён тестом, поддержаны формы множественного
  числа; серверные ошибки — словарь `errors.*`.
- Переключатель RU/EN «Язык интерфейса» (страница «Настройки»,
  раздел «Настройки рантайма») применяется мгновенно, выбор
  запоминается в браузере, язык браузера `ru` включает русский
  автоматически; локали AntD и dayjs следуют языку.

## Изменения runtime и эксплуатации

- Защита work branch: `git ls-remote` до clone — ветка, занятая на
  remote, завершает запуск с CHECKOUT_FAILED сразу, а не теряет работу
  агента при публикации (non-fast-forward push даёт новый код
  WORK_BRANCH_REJECTED); несоответствие work_branch и target_branch
  ловится по каждому репозиторию запуска.
- Stderr coding agent пишется в `agent.stderr.log` по каждой попытке
  ноды и ask-запросу; эндпоинт лога ноды принял `source=stderr`, в
  панели ноды — переключатель Stdout/Stderr (появляется, когда агент
  писал в stderr).
- Публикация: параллельные approve/retry и старт publish-job —
  атомарные условные UPDATE, двойная публикация исключена; опрос merge
  PR — без длинной транзакции БД.
- Аудит: `audit_events.sequence_no` назначается sequence БД
  (`audit_event_seq`) — конкурентная запись не даёт коллизий.
- Списки: пагинация в БД (`GET /api/runs`,
  `GET /api/projects/{projectId}/runs`), текущие gate — одним
  batch-запросом, индекс `idx_audit_events_event_time` ускоряет дашборд
  Overview.
- Сбой на пути auto-retry переводит запуск в FAILED (RETRY_PATH_FAILED)
  вместо вечного RUNNING; отключён интерактивный Spring Shell, пул
  планировщика — 4 потока; поддержана работа запусков и тестов на
  Windows.

## Исправления

- UI: поля Instruction/Comment на Human Gate и в human_input
  авторастягиваются (4–12 строк); кнопка Stop — только у активных
  запусков; граф запуска — сверху вниз; поля диалога создания
  пользователя очищаются; копирование user request и данных из панели
  узлов — без Clipboard API.
- Flow editor: Save/Publish больше не ломают YAML спецсимволами
  (двоеточие с пробелом, ведущая `*`, значения null/true); драфт не
  теряется при перезагрузках; рёбра on_rework обходят ноды.
- Публикация и каталог: многострочные commit message идут в git через
  `--file`; создание Skill не падает с «Skill kind is required»; опция
  PR снова доступна в формах запуска и расписаний; смена flow не
  сбрасывает переопределения веток.
- Takeover: после старта browser editor открывается вкладка Code (Pull
  Diff остался для External IDE); ассистент устойчивее к гонкам —
  идемпотентность по `turn_id`, строки gate-чатов переживают сбои
  поллинга.

## Несовместимые изменения

- launch_source автоматических запусков: `schedule`, `external_api`,
  `benchmark`, `flow_debugger` вместо маскировки под `run_console`.
- Создание запуска flow с AI-нодами при недоступном каталоге моделей
  агента даёт CODING_AGENT_MODEL_CATALOG_UNAVAILABLE (HTTP 503).
- `GET /api/projects/{projectId}/runs`: `limit` (по умолчанию 10)
  теперь ограничивает выдачу — раньше возвращался весь список.
- Второй параллельный approve/retry/старт publish-job отклоняется
  (400/409) вместо молчаливой двойной публикации.
- Debug-режим `POST /api/runs` (`debug_mode=true`): сервер форсирует
  publish_mode=branch и назначает work_branch;
  `GET /api/settings/publish-modes?context=debug` возвращает branch
  вместо local.
- Маршрут `/flow-debug` закрыт ролевым гардом: PRODUCT_OWNER и
  TEAM_MEMBER редиректятся на /overview.
- Из UI удалена секция «Очистка системы» (безвозвратное удаление
  старых запусков по дате); `POST /api/runs/purge` сохранён.

## Изменения данных и конфигурации

При старте backend Liquibase применяет аддитивный changelog `090`–`098`
(CREATE TABLE/INDEX/SEQUENCE, ADD COLUMN — ничего не удаляется):

- `090`, `091` — sequence `audit_event_seq` для нумерации аудита и
  индекс `idx_audit_events_event_time`;
- `092`, `093`, `097` — таблицы ассистента (`assistant_conversations`,
  `assistant_chat_messages`, `gate_conversation_link`,
  `assistant_proposals`), `context_key`, soft delete и разовый перенос
  легаси `gate_chat_messages` в GATE-диалоги (только PostgreSQL);
- `094` — журнал очистки `run_workspace_cleanup_log`;
- `095`, `096` — колонки `runs.launch_params_json` и
  `runs.model_resolution_json`;
- `098` — таблица `server_metric_samples`.

Новые системные настройки (`GET/PUT /api/settings/runtime`):
`runtime.assistant_max_sessions` = 2,
`runtime.assistant_turn_timeout_seconds` = 600,
`runtime.assistant_chars_per_token` = 3,
`runtime.assistant_staleness_margin_tokens` = 130000,
`runtime.default_coding_model` (не задана), а также параметры раздела
«Состояние сервера» — значения указаны выше. Сессии ассистента делят
лимит `runtime.acp_max_live_processes` с запусками.

В `application.yml` добавлены `spring.mvc.async.request-timeout:
660000`, `spring.task.scheduling.pool.size: 4`,
`spring.shell.*.enabled: false` и `assistant.chat.retention-days: 30`
(0 — хранить чаты вечно).

## Перед выпуском

`backend/src/main/resources/application.yml` содержит значения релиза:

```yaml
app:
  version: 2.1.0
  nightly: false
```

Перед созданием артефактов 2.1.0 убедитесь, что сборка или окружение не
переопределяют эти значения (build генерирует только `app.commit`).

## Обновление с 2.0.0

Миграции `090`–`098` применяются Liquibase при старте backend и меняют
схему аддитивно. Пошаговая процедура: [обновление с 2.0.0 до
2.1.0](./upgrade-2.0.0-to-2.1.0.md).
