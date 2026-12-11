# Журнал действий

Журнал действий записывает, кто, когда и что сделал в платформе: вход и выход, изменения проектов и настроек, решения по гейтам, выгрузки. Сюда же попадают события, которые происходят без участия человека, — жизненный цикл запусков, публикация, вызовы интеграций. По журналу разбирают инциденты и отвечают на вопрос «откуда взялось это изменение».

## Кто видит журнал

- Журнал видят пользователи с ролью `ADMIN` и аудиторы (роль `AUDITOR`); журнал открывается пунктом меню «Журнал действий».
- Аудитор не видит ничего, кроме журнала: остальное API платформы отвечает ему отказом в доступе, и каждый такой отказ тоже попадает в журнал.
- Обычному пользователю журнал недоступен — ни страница, ни API, ни выгрузка.
- Включение и срок хранения категорий меняет администратор в настройках платформы, раздел «Настройки хранения аудита».

## Категории и типы событий

У каждой категории свой включатель и свой срок хранения. Срок по умолчанию — 365 дней у всех категорий.

| Категория | Типы событий | Что записывается | По умолчанию |
| --- | --- | --- | --- |
| `auth` | `LOGIN`, `LOGIN_FAILED`, `LOGOUT`, `SESSION_EXPIRED`, `ACCESS_DENIED` | вход, неудачный вход, выход, истёкшая сессия, отказ в доступе — на любом запросе, включая чтение | включена |
| `user_mutation` | `USER_MUTATION` | изменения через REST: проекты, расписания, профили запуска, серверы MCP, вебхуки, команды, записи каталога | включена |
| `scheduler_mutation` | `SCHEDULER_MUTATION` | запуск по расписанию — от имени автора расписания | включена |
| `assistant` | `ASSISTANT_REQUEST`, `ASSISTANT_DECIDED` | запросы к ассистенту и решения по его предложениям | включена |
| `user_view` | `USER_VIEW` | просмотр сущности, списка, журнала запуска или раздела администрирования — без содержимого | выключена |
| `secret_view` | `SECRET_VIEW` | создание и показ ключей и токенов — без значения | включена |
| `admin` | `ADMIN_SETTINGS_CHANGED`, `ADMIN_ROLE_CHANGED`, `ADMIN_USER_CHANGED`, `ADMIN_AUDIT_TOGGLED` | настройки платформы, роли и учётные записи, состав команд, настройки самого журнала | включена |
| `export` | `EXPORT`, `JOURNAL_ACCESSED`, `JOURNAL_PURGED`, `JOURNAL_ARCHIVED` | выгрузка журнала, доступ к его записям, очистка и архивирование строк | включена |
| `api_key_used` | `API_KEY_USED` | запросы по API-ключу — не чаще одного события на ключ за минуту | включена |
| `system` | `RUN_EVENT`, `GATE_EVENT`, `AGENT_EVENT`, `PUBLICATION_EVENT`, `INTEGRATION_CALL`, `AUDIT_DELIVERY_FAILED` | жизненный цикл запусков, гейты, вызовы агента и расход токенов, публикация, исходящие вызовы интеграций, отчёты о доставке | включена |

Действия системных событий:

- `RUN_EVENT`: `run.created`, `run.started`, `run.queued`, `run.resumed`, `run.completed`, `run.failed`, `run.crashed`, `run.cancelled`, `run.stage_changed`, `run.node_started`, `run.node_failed`, `run.node_cancelled`;
- `GATE_EVENT`: `gate.opened`;
- `AGENT_EVENT`: `agent.invocation_started`, `agent.invocation_finished`, `agent.session_selected`, `agent.token_usage`;
- `PUBLICATION_EVENT`: `publication.started`, `publication.commit_succeeded`, `publication.pr_succeeded`, `publication.push_succeeded`, `publication.pr_group_merged`, `publication.pr_group_rejected`, `publication.failed`.

Создание запуска человеком записывается один раз — как изменение, и ссылается на созданный запуск; запуск по расписанию — событием `SCHEDULER_MUTATION`.

Срабатывание расписания, не создавшее запуск, тоже оставляет событие с результатом `FAILURE` и кодом ошибки расписания. Для планировщика это `run.launch_blocked` (мешает активный запуск) и `run.launch_failed`; для ручного запуска — `run_schedules.trigger`, в том числе когда расписание на паузе и запрос отклонён. Запуска у такого события нет, поэтому оно ссылается на расписание.

## Контракт записи

Каждое событие — запись `UserActivityEvent`. Одна и та же запись в одном формате идёт в таблицу `user_activity_events`, в локальный буфер на диске и в топик Kafka; версия схемы — `schema_version` = 1. Поля без значения в запись не попадают.

| Поле | Назначение |
| --- | --- |
| `schema_version` | версия схемы записи; сейчас `1` |
| `id` | уникальный идентификатор события |
| `occurred_at` | момент события по часам сервера, UTC, с миллисекундами |
| `user_id` | логин актёра; `system` — у события без пользователя, `anonymous` — у неудачного входа без имени |
| `username_snapshot` | отображаемое имя актёра на момент события |
| `event_type` | тип события — код из таблицы выше |
| `action` | имя действия, например `projects.update` или `run.failed` |
| `entity_type` | тип сущности, над которой выполнено действие: `project`, `run`, `user_activity` и другие |
| `entity_id` | идентификатор сущности |
| `entity_title` | название сущности на момент события |
| `project_id` | идентификатор проекта, к которому относится действие |
| `result` | `SUCCESS`, `FAILURE` или `DENIED` |
| `error_code` | код ошибки неуспешного действия |
| `error_message` | текст ошибки после маскировки, до 500 символов — только у неуспешных действий |
| `ip` | адрес пользователя, полностью |
| `user_agent` | заголовок `User-Agent` запроса |
| `http_method` | метод HTTP-запроса |
| `http_path` | путь запроса |
| `request_id` | идентификатор запроса; общий у всех событий одного запроса |
| `status_code` | код состояния ответа |
| `on_behalf_of` | чьими правами выполнено действие: `system`, `agent:<id>` или `api_key:<имя ключа>` |
| `scheduled` | действие выполнено по расписанию |
| `coalesce_count` | сколько повторов объединяет событие |
| `details` | параметры действия после маскировки; ключи — в следующем разделе |
| `session_id` | идентификатор сессии входа — у всех событий сессии, не только у входа и выхода; у запроса по API-ключу — идентификатор ключа; пустой при входе через внешнего провайдера и у системных событий |
| `auth_method` | способ входа: `session` (логин и пароль), `oidc` (внешний провайдер) или `api_key` |
| `source_node` | имя экземпляра, записавшего событие |

Поля `ip`, `user_agent`, `http_method`, `http_path`, `request_id`, `status_code`, `session_id` и `auth_method` относятся к запросу, в рамках которого произошло действие; у событий вне запроса — например, запуска по расписанию или очистки журнала — они пустые.

`error_message` заполняется там, где ошибка известна журналу: отказ в доступе, ошибка запроса, отклонённая настройка журнала, сбой запуска или публикации, отказ интеграции, потеря событий доставки, неудачный вход (текст той же ошибки, которую получил клиент).

## Ключи `details`

Состав зависит от события. Значения маскируются: пароли, токены и секреты — только факт; маскировка идёт по имени ключа, по значению, а также двумя правилами самого журнала — присваивание секрета в свободном тексте (`token=…`, `secret: …`) и пароль в адресе (`https://user:pass@host`). Пределы: 500 символов на строку, 40 ключей, 50 элементов списка, глубина 4.

| Событие | Ключи `details` |
| --- | --- |
| Отказ в доступе (`ACCESS_DENIED`) | `resource` — шаблон маршрута или путь; `reason` — причина |
| Просмотр (`USER_VIEW`) | `view_kind` — `admin_section`, `log` или `resource`; `section` — раздел или вид ресурса; `records_number` — число записей, если ответ — список |
| Доступ к журналу (`JOURNAL_ACCESSED`) | фильтры выборки: `q`, `user`, `types`, `categories`, `project_id`, `entity_type`, `entity_id`, `result`, `from`, `to`, `limit`; `records_number` — число выданных записей |
| Очистка и архив (`JOURNAL_PURGED`, `JOURNAL_ARCHIVED`) | `category`, `rows`, `oldest`, `newest` — категория, число строк, самый старый и самый новый удалённый момент; у очистки — `reason` (`retention` — истёк срок, `overflow` — квота); у архива — `batch_id`, `checksum`, `bytes` |
| `RUN_EVENT` | `launch_source`, `flow_canonical_name`, `target_branch`, `ai_session_mode`, `publish_mode`, `reason`, `queued_reason`, `terminal_status`, `previous_run_status`, `from_status`, `transition`, `target_node_id`, `node_id`, `node_kind`, `attempt_no`, `error_code`, `error_message` |
| `GATE_EVENT` | `gate_kind`, `assignee_role`, `turn_no` |
| `AGENT_EVENT` | `node_id`, `node_model`, `session_mode`, `status`, `stop_reason`, `turn_no`, `requested_model`, `effective_model`, `usage` |
| `PUBLICATION_EVENT` | `publish_mode`, `publish_commit_sha`, `pr_url`, `pr_number`, `work_branch`, `repositories`, `rejected_repositories`, `step`, `error_code`, `error_message`, `outcome` |
| `INTEGRATION_CALL` | `destination_system` — имя системы-адресата; `status` — код состояния или транспортный код (`http_502`, `transport_error`) |
| `AUDIT_DELIVERY_FAILED` | `failed_batches`, `delayed_events`, `lost_events` — число неудачных батчей, событий с задержкой и потерянных; `first_failure_at`, `recovered_at` — момент первого сбоя и восстановления; `error` — текст ошибки |
| Изменение сущности (`USER_MUTATION`) | `changes` — `{поле: {old, new}}`; `created` — состояние после создания; `before` и `deleted: true` — состояние перед удалением |
| Настройки платформы (`ADMIN_SETTINGS_CHANGED`) | изменившийся ключ настройки — `{old, new}`; ключ с секретом — `{changed: true}`; у сервера MCP из общих настроек — дополнительно `changes`, `created` или `before` |
| Настройки журнала (`ADMIN_AUDIT_TOGGLED`) | `category`, `changes` — включение и срок, было и стало; у отклонённой попытки — `requested`, `reason` |
| Роли и учётные записи (`ADMIN_ROLE_CHANGED`, `ADMIN_USER_CHANGED`) | `global_role`, `team_role`, `display_name` — было и стало; блокировка и разблокировка — действия `admin.user.blocked` и `admin.user.unblocked` с `block_status` |
| Состав команды (`ADMIN_ROLE_CHANGED`) | `object_login` — логин сотрудника; `team_id`, `team`, `team_role` — было и стало; действия `teams.member_added`, `teams.member_removed`, `teams.member_moved`, `teams.member_role_changed` |
| Сохранение записи каталога (`USER_MUTATION`) | `name`, `lifecycle_status`, `flow_kind` или `skill_kind`, `risk_level`, `scope`, `team_code`, `publish`, `release`, `base_version`, `files_number`, `version` |
| Решение по гейту и заявке на публикацию | `decision`, `comment`, `reviewer_role`, `instruction_present`, `artifacts_number`, `answers_number` |

Разница полей есть у шести сущностей: проект, профиль запуска, сервер MCP (включая сервер из общих настроек), исходящий вебхук, команда, расписание. Вложенные ресурсы проекта — сами сущности: `/api/projects/{projectId}/mcp-servers/{id}` меняет `mcp_server`, а не проект. Создание несёт состояние после, удаление — состояние до; при неуспешном ответе разницы в событии нет. У проекта в разницу входят репозитории (адрес и ветка по алиасу) и шаблоны публикации (размер каждого шаблона, без текста). Профиль запуска сохраняется по имени, поэтому разница отличает создание от обновления и по нему.

## Что не записывается

- Пароли, токены и секреты — только факт; у вебхука — факт наличия токена, у сервера MCP — конфигурация, в которой секреты заменены ссылками.
- Текст переписки с ассистентом, вывод агента, промпты и диффы.
- Текст логов и содержимое сущностей: просмотр записывается видом ресурса и числом записей, изменение — разницей полей.
- YAML, разметка и файлы записей каталога.
- Адрес и заголовки исходящих вызовов интеграций — только имя системы-адресата.
- Ответ 401: запрос без действующего входа не является действием человека.

## Как читать события вне интерфейса

Журнал можно забирать тремя способами; все отдают одни и те же записи.

- **Топик Kafka.** При `audit.user-activity.sink=kafka` backend публикует каждую запись JSON-сообщением в топик `user-activity-events`; сообщение равно записи контракта. Включение и переменные подключения — в [руководстве по установке](../getting-started/docker-installation.md#куда-пишет-журнал-действий).
- **Таблица `user_activity_events`.** В режиме по умолчанию (`sink=jdbc`) записи лежат в базе платформы; колонки соответствуют полям записи, детали — в колонке `details_json`.
- **Выгрузка CSV.** `GET /api/user-activity/export` отдаёт выборку тем же фильтрам, что страница: пользователь, типы, категории, проект, сущность, результат, период, поиск. Файл — UTF-8 с BOM, разделитель `;`. Колонки повторяют поля записи с отличиями: добавлены `seq` и `category`, признак расписания называется `is_scheduled`, детали — колонка `details_json`; полей `id`, `request_id` и `schema_version` в файле нет. Выгрузка доступна администратору и аудитору и записывается событием `EXPORT`.

Запись идемпотентна: повторная доставка события с тем же `id` не создаёт вторую строку.

## Настройки

Настройки журнала задаются в `application.yml`, блок `audit.user-activity`, и переменными окружения.

| Ключ | Переменная окружения | По умолчанию | Что делает |
| --- | --- | --- | --- |
| `sink` | `AUDIT_USER_ACTIVITY_SINK` | `jdbc` | куда уходят события: `jdbc` — в таблицу, `kafka` — в топик |
| `kafka.topic` | `AUDIT_USER_ACTIVITY_KAFKA_TOPIC` | `user-activity-events` | топик, в который пишутся и из которого читаются события |
| `kafka.consumer.enabled` | `AUDIT_USER_ACTIVITY_KAFKA_CONSUMER_ENABLED` | `false` | читатель топика: прочитанные события записываются в базу |
| `kafka.consumer.group-id` | `AUDIT_USER_ACTIVITY_KAFKA_GROUP_ID` | `user-activity-audit` | группа потребителя читателя |
| `queue-capacity` | — | `10000` | вместимость буфера записи; при заполнении событие пишется в нити запроса |
| `batch-max-size` | — | `500` | сколько событий уходит одним батчем, пока нить записи занята |
| `view-coalesce-seconds` | — | `60` | окно в секундах, в котором повторный просмотр того же ресурса не пишется отдельно |
| `api-key-coalesce-seconds` | — | `60` | окно в секундах не более одного события на API-ключ |
| `source-node` | `AUDIT_USER_ACTIVITY_SOURCE_NODE` | `HOSTNAME` | имя экземпляра в каждом событии |
| `trusted-proxies` | `AUDIT_USER_ACTIVITY_TRUSTED_PROXIES` | пусто | обратные прокси (IP или CIDR через запятую), которым доверяется `X-Forwarded-For`; в compose-поставке — стандартные сети Docker |
| `mandatory-categories` | `AUDIT_USER_ACTIVITY_MANDATORY_CATEGORIES` | пусто | категории, которые нельзя выключить и которым нельзя менять срок хранения |
| `min-retention-days` | `AUDIT_USER_ACTIVITY_MIN_RETENTION_DAYS` | `0` | нижняя граница срока хранения для любой категории |
| `archive-dir` | `AUDIT_USER_ACTIVITY_ARCHIVE_DIR` | пусто | каталог архивных пакетов; пусто — строки удаляются без копии |
| `spool-dir` | `AUDIT_USER_ACTIVITY_SPOOL_DIR` | пусто | локальный буфер для событий, не записанных к моменту остановки; каталог должен быть свой у каждого экземпляра |
| `storage-max-rows` | `AUDIT_USER_ACTIVITY_STORAGE_MAX_ROWS` | `0` | квота журнала в строках; `0` — без квоты |
| `storage-warn-percent` | — | `80` | доля квоты в процентах, на которой пишется предупреждение |
| `storage-force-percent` | — | `95` | доля квоты в процентах, на которой старейшие строки уходят в архив и удаляются |
| `cleanup-cron` | — | `0 17 3 * * *` | расписание очистки строк с истёкшим сроком хранения |
| `events.<категория>.enabled`, `events.<категория>.retention-days` | — | по таблице категорий; срок — `365` | включение и срок хранения категории; в рантайме перекрываются настройками журнала |

В YAML ключ категории пишется через дефис: `user-mutation`, `secret-view`.

## Доставка и хранение

Отказ хранилища не теряет событие сразу: батч, который хранилище не приняло, повторяется с растущей паузей — от секунды до минуты, — а когда всё накопленное записано, в журнал попадает отчёт `AUDIT_DELIVERY_FAILED` (`audit.delivery_recovered` — всё дописано с задержкой, `audit.delivery_lost` — часть событий потеряна). Состояние доставки видно в сводке страницы: `failed_writes` — не принято с первого раза, `pending_writes` — ждут хранилища.

Очистка идёт раз в сутки. Каждая удалённая партия отмечается событиями `JOURNAL_ARCHIVED` и `JOURNAL_PURGED`. Подробности — в руководстве по установке: [доставка событий](../getting-started/docker-installation.md#доставка-событий), [политика ведения журнала](../getting-started/docker-installation.md#политика-ведения-журнала).

[Назад: обновление и откат](upgrading.md) · [К разделу](README.md)
