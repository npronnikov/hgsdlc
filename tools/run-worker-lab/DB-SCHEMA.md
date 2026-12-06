# Схема PostgreSQL стенда исполнения Run

> Этот документ описывает схему исходного прототипа. Текущий режим использует миграции backend и [миграцию кластера](runtime/cluster/src/main/resources/db/changelog/lab-cluster.sql).

## Стартовые вложения в текущем cluster runtime

Отдельная таблица `run_launch_input` уже входит в миграцию кластера:

```sql
CREATE TABLE run_launch_input (
    run_id uuid PRIMARY KEY REFERENCES runs(id) ON DELETE CASCADE,
    files_json text NOT NULL
);
```

Одна строка содержит массив `{name, content_base64}` исходных вложений Run. При отсутствии вложений строки нет. Она создаётся в той же транзакции, что Run и ответ по ключу идемпотентности. Владелец читает оригиналы при подготовке CREATED и материализует прежние `.hgsdlc/user_ctx/`; манифест путей фиксируется с готовностью workspace.

Retention выбирает только свои Run по `worker_id`, сохраняет `.hgsdlc` и строку вложений. Удаление самого Run через purge или reset удаляет `run_launch_input` каскадно. Задания `lab_workspace_purge` переживают удаление Run и позволяют своему воркеру дочистить диск после возвращения. Наблюдение таблицы в панели вычисляет имя, размер и SHA-256 исходной загрузки, не выдавая Base64. Файлы HUMAN_INPUT Gate хранятся отдельно в `run_input_blob`.

## Кластерные сервисы

| Таблица / поле | Контракт |
| --- | --- |
| `idempotency_keys.response_status` | HTTP status короткой квитанции в той же транзакции, что её результат; nullable для старых записей. |
| `run_gate_request.action=REVIEW_OUTCOME` | Замороженное решение review; команда и Run=QUEUED фиксируются вместе с последним единогласным голосом. |
| `lab_settings_revision` | Общая монотонная ревизия в транзакции настроек. |
| `run_workers.settings_applied_revision`, `settings_applied_at`, `settings_apply_error` | Подтверждение применения локальных объектов JVM после успеха. |
| `lab_assistant_assignment` | `conversation_id` PK/FK, постоянный `worker_id`, необязательный `bound_run_id`. |
| `lab_cluster_role` | Постоянное назначение роли `catalog` одному worker. |
| `server_metric_samples.worker_id`, `incarnation_id` | Раздельная история по воркерам/JVM; старые образцы без меток исключены. |
| `benchmark_run_cases.worker_id` | Владелец эталона сохраняется после удаления исходного Run. Кандидат, evidence и judge используют его. |
| `lab_workspace_purge.target_kind` | `RUN` или `BENCHMARK_EVIDENCE`; PK `(run_id,worker_id,target_kind)`. Задание подтверждается после очистки собственного PVC. |

Уведомления настроек и wake выполняются после commit. Удаление benchmark сохраняет задания очистки evidence до удаления метаданных; недоступный worker дочищает `benchmark-evidence/<benchmark_run_id>` после возвращения. Назначенные Run и каталог не переносятся при offline.

## Исходный прототип

Рабочие таблицы находятся в схеме `lab_runtime`. Liquibase ведёт историю миграций в `public.databasechangelog` и блокировку обновлений в `public.databasechangeloglock`. [Миграции стенда](worker-app/src/main/resources/db/worker-lab.sql)

## Таблицы и владельцы записи

| Таблица | Назначение | Кто работает с ней |
| --- | --- | --- |
| `lab_identity` | Маркер создания схемы стенда | Liquibase |
| `projects` | Лабораторный проект и правило допуска Run к исполнению | `RunRepositoryAdapter`, `RunStateTxService` |
| `run_workers` | Реестр воркеров, их инкарнаций и heartbeat | `WorkerRepositoryAdapter`, `WorkerRegistryService` |
| `runs` | Текущее состояние, назначение и очередь Run | `RunRepositoryAdapter`, `RunStateTxService` |
| `run_repositories` | Исходные ветки и фактические Git-коммиты checkout | `RunRepositoryAdapter`, `RunWorkspaceAdapter` |
| `node_executions` | Попытки исполнения нод, ACP-сессии и повторы | `RunRepositoryAdapter`, `RunStateTxService`, `AcpTurnRunner` |
| `gate_instances` | Текущий экземпляр ожидания, версии и принятое решение | `GateRepositoryAdapter`, `GateDecisionService`, `RunStateTxService` |
| `gate_messages` | Комментарии обсуждения Gate | `GateRepositoryAdapter`, `GateDecisionService` |
| `gate_review_cycles` | Состояние и версия цикла ревью | `GateReviewRepositoryAdapter`, `GateDecisionService` |
| `gate_review_votes` | Вердикты по ролям в цикле ревью | `GateReviewRepositoryAdapter`, `GateDecisionService` |
| `run_input_blob` | Принятые байты ввода, уточнения или контекста rework | `GateRepositoryAdapter`, `GateDecisionService`, `RunTickService` |
| `artifact_versions` | Путь и хеш файла, применение которого владелец подтвердил транзакцией | `GateRepositoryAdapter`, `RunStateTxService.applyGate` |
| `idempotency_keys` | Ключ, отпечаток запроса и сохранённый ответ | `RequestReceiptRepositoryAdapter` |
| `run_effect` | Целевой SHA и подтверждение Git-публикации по каждому репозиторию | `RunRepositoryAdapter`, `RunEffectService`, `RunStateTxService` |
| `run_events` | Журнал переходов и действий по Run со снимками связанных таблиц | `RunRepositoryAdapter.event`, `ObservationReaderAdapter`, `RunTraceReaderAdapter` |

## ER-диаграмма

Связи на диаграмме соответствуют объявленным внешним ключам PostgreSQL. Указатели, которые проверяет приложение, перечислены после диаграммы.

```mermaid
erDiagram
    projects ||..o{ runs : project_id
    run_workers ||..o{ runs : worker_id
    runs ||--o{ run_repositories : run_id
    runs ||..o{ node_executions : run_id
    node_executions |o..o{ node_executions : retry_of
    runs ||..o{ gate_instances : run_id
    node_executions |o..o{ gate_instances : execution_id
    gate_instances ||..o{ gate_messages : gate_id
    gate_instances ||..o| gate_review_cycles : gate_id
    gate_review_cycles ||--o{ gate_review_votes : cycle_id
    gate_instances ||--o| run_input_blob : gate_id
    gate_instances ||--o| artifact_versions : gate_id
    runs ||--o{ run_effect : run_id
    runs ||..o{ run_events : run_id
    lab_identity {
        boolean id PK
        timestamptz created_at
    }
    idempotency_keys {
        text actor PK
        uuid request_key PK
        text fingerprint
        jsonb response
    }
```

- `runs.active_attempt` и `runs.retry_of` указывают на `node_executions.id`.
- `runs.gate_id` указывает на текущий Gate. В `WAITING_GATE` Run ждёт решения. В `QUEUED` с тем же `gate_id` воркеру предстоит применить принятое решение.
- `run_effect.effect_key` соответствует `run_repositories.alias` в пределах одного Run.
- `run_workers.incarnation_id` хранит текущую инкарнацию для проверки назначения и команд. `run_events.incarnation_id` указывает, какая JVM записала событие. При Stop воркер находит локальный слот по `run_id`.

## Поля

`PK` — первичный ключ. `FK` — внешний ключ PostgreSQL. `NULL` отмечает необязательное поле. В составном `PK` уникальна комбинация отмеченных полей.

### `lab_identity`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `id` | `boolean`, PK, `CHECK (id)` | Ключ единственной возможной строки-маркера. Миграция вставляет значение `true`. |
| `created_at` | `timestamptz` | Когда создан маркер по часам БД. |

### `projects`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `id` | `uuid`, PK | Идентификатор проекта. Строка блокируется при проверке и записи допуска. |
| `parallel_allowed` | `boolean` | Разрешает запуск нескольких активных Run в проекте. |

### `run_workers`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `worker_id` | `text`, PK | Стабильное имя воркера, например `dc1/run-0`. Сохраняется при рестарте JVM. |
| `incarnation_id` | `uuid` | Идентификатор текущего запуска JVM. Используется для проверки полномочий воркера на запись. |
| `advertised_url` | `text` | HTTP-адрес, по которому другим pod доступен этот воркер. |
| `volume_id` | `uuid` | Идентификатор тома. При регистрации сверяется с ранее сохранённым значением. |
| `status` | `text`, CHECK | `STARTING`, `READY` или `UNREACHABLE`. При выборе владельца дополнительно проверяется возраст heartbeat. |
| `capacity` | `integer`, `CHECK (capacity >= 0)` | Число локальных слотов. При нуле воркер исключается из выбора владельца. |
| `heartbeat_at` | `timestamptz` | Время последнего подтверждения активности по часам PostgreSQL. |

### `runs`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `id` | `uuid`, PK | Идентификатор Run. |
| `project_id` | `uuid`, FK → `projects.id` | Проект, по которому проверяется разрешённый параллелизм. |
| `worker_id` | `text`, NULL, FK → `run_workers.worker_id` | Воркер-владелец Run. NULL во время ожидания допуска и после отмены до назначения. |
| `assignment_version` | `bigint`, по умолчанию `1` | `0` до назначения, `1` после выбора владельца. Уже назначенные Run не переносятся; версия сохраняется при потере связи и рестарте владельца и проверяется при поздних командах. |
| `resource_version` | `bigint`, по умолчанию `0` | Версия записи Run, которую возвращает REST API. PostgreSQL увеличивает её при каждом UPDATE. |
| `created_by` | `text`, NULL | Оператор создания Run. |
| `created_at` | `timestamptz` | Время приёма команды создания. Используется при сортировке списка Run. |
| `status` | `text` | Состояние жизненного цикла. `WAITING_PROJECT` ждёт допуска, `CREATED` готовит workspace, `QUEUED` ждёт исполнения в готовом workspace. |
| `position` | `text`, по умолчанию `AI1` | Текущая позиция Flow — `AI1`, `AI_FOLLOWUP`, `AI2`, `COMMAND` или `PUBLISH`. |
| `flow_canonical_name` | `text` | Имя выбранного Flow. |
| `session_mode` | `text` | Общая ACP-сессия на Run или отдельные сессии на попытки. |
| `feature` | `text` | Текст задачи, переданный при создании Run. |
| `active_attempt` | `uuid`, NULL | Текущая попытка. Сохраняется при ожидании ответа на уточнение. |
| `shared_session` | `uuid`, NULL | ACP-сессия, которую Run использует в общем режиме. |
| `gate_id` | `uuid`, NULL | Текущий Gate до применения решения. |
| `context` | `text`, NULL | Ответ на уточнение или собранная инструкция rework для следующего промпта. |
| `retry_of` | `uuid`, NULL | Ссылка на попытку, которую явно разрешили повторить. При создании новой попытки переносится в её `retry_of`. |
| `error` | `text`, NULL | Диагностика ошибки исполнения, подготовки или публикации. |
| `queued_at` | `timestamptz` | Время постановки, по которому сортируется очередь. При равенстве используется `id`. |

Манифест лежит на томе воркера. Готовность workspace определяется по сохранённым `base_sha` всех репозиториев Run.

Индекс `lab_run_queue (worker_id, status, queued_at, id)` поддерживает поиск работы для конкретного владельца. Частичные индексы `lab_project_waiters` и `lab_project_active_runs` ускоряют поиск первого ожидающего и проверку занятости проекта.

### `run_repositories`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `run_id` | `uuid`, PK, FK → `runs.id` | Run, для которого указана исходная ветка. |
| `alias` | `text`, PK | Имя репозитория в workspace, обычно `app` или `lib`. |
| `source_ref` | `text`, по умолчанию `refs/heads/main` | Исходная ветка, которую воркер читает после допуска. |
| `base_sha` | `text`, NULL | Фактический SHA checkout. Записывается вместе с готовностью workspace. |

### `node_executions`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `id` | `uuid`, PK | Идентификатор попытки исполнения ноды. |
| `run_id` | `uuid`, FK → `runs.id` | Run, которому принадлежит попытка. |
| `position` | `text` | Позиция Flow, которую исполняет попытка. |
| `tick_id` | `uuid` | Тик, которому разрешено сохранить результат. Обновляется при возобновлении той же попытки. |
| `session_id` | `uuid`, NULL | ACP-сессия. Для командной ноды допускается `NULL`. |
| `retry_of` | `uuid`, NULL, FK → `node_executions.id` | Предыдущая попытка, из которой создан явный повтор. |
| `status` | `text` | Состояние попытки — `RUNNING`, `WAITING_GATE`, `COMPLETED`, `CRASHED`, `FAILED` или `CANCELLED`. |
| `started_at` | `timestamptz` | Время первоначального создания попытки. |

### `gate_instances`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `id` | `uuid`, PK | Идентификатор конкретного экземпляра Gate. |
| `run_id` | `uuid`, FK → `runs.id` | Run, для которого открыт Gate. |
| `execution_id` | `uuid`, NULL, FK → `node_executions.id` | Попытка, открывшая Gate. |
| `kind` | `text` | Тип ожидания — `CLARIFICATION`, `HUMAN_INPUT` или `HUMAN_APPROVAL`. |
| `version` | `bigint`, по умолчанию `1` | Версия для проверки конкурентных решений. |
| `status` | `text`, по умолчанию `OPEN` | Этап Gate — `OPEN`, `REVIEW`, `FINAL_DECISION`, `ACCEPTED`, `APPLIED` или `CANCELLED`. |
| `prompt` | `text` | Вопрос или инструкция для оператора. |
| `decision` | `text`, NULL | Принятое действие — `ANSWER`, `SUBMIT_INPUT`, `APPROVE` или `REWORK`. |
| `discussion_version` | `bigint`, по умолчанию `0` | Версия обсуждения. Увеличивается при добавлении сообщения и проверяется для rework. |

### `gate_messages`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `id` | `uuid`, PK | Идентификатор сообщения. |
| `gate_id` | `uuid`, FK → `gate_instances.id` | Gate, к обсуждению которого относится сообщение. |
| `actor` | `text` | Лабораторный идентификатор автора. |
| `body` | `text` | Текст комментария. |
| `created_at` | `timestamptz` | Время записи сообщения, используется при сортировке обсуждения. |

### `gate_review_cycles`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `id` | `uuid`, PK | Идентификатор цикла ревью. |
| `gate_id` | `uuid`, UNIQUE, FK → `gate_instances.id` | Gate, для которого открыт цикл. У одного экземпляра Gate может быть один цикл. |
| `version` | `bigint`, по умолчанию `1` | Версия цикла. После каждого принятого голоса следующий запрос должен указать новую версию. |
| `state` | `text`, по умолчанию `OPEN` | Состояние цикла — `OPEN`, `COMPLETED`, `RETURNED_TO_ASSIGNEE` или `CANCELLED`. |
| `initial_verdict` | `text`, NULL | Исходный `APPROVE` или `REWORK`. NULL у ранее открытых циклов. |
| `comment` | `text`, NULL | Комментарий к исходному вердикту. |
| `instruction` | `text`, NULL | Исходная инструкция при вердикте `REWORK`. |
| `review_comments_included` | `boolean`, по умолчанию `false` | Показывает, включил ли оператор обсуждение в инструкцию доработки. |

### `gate_review_votes`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `cycle_id` | `uuid`, PK, FK → `gate_review_cycles.id` | Цикл, в котором записан голос. |
| `role_name` | `text`, PK | Роль `OWNER` или `QA`. Одна запись на роль в пределах цикла. |
| `actor` | `text` | Оператор, подавший голос. |
| `decision` | `text` | Вердикт `APPROVE` или `REWORK`. |
| `reason` | `text`, NULL | Пояснение к голосу. Пояснения к `REWORK` включаются в контекст доработки. |

### `run_input_blob`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `gate_id` | `uuid`, PK, FK → `gate_instances.id` | Gate с принятым вводом. Максимум одна запись на Gate. |
| `bytes` | `bytea` | Принятые байты ответа, файла или собранного контекста rework до применения владельцем. |
| `digest` | `text` | SHA-256 сохранённых байтов. |

### `artifact_versions`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `gate_id` | `uuid`, PK, FK → `gate_instances.id` | Gate, результат которого применён на томе. Максимум одна запись на Gate. |
| `path` | `text` | Относительный путь применённого файла. В текущем Flow это `requirements.md`. |
| `digest` | `text` | SHA-256 подтверждённой версии файла. |

### `idempotency_keys`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `actor` | `text`, PK | Оператор, которому принадлежит ключ. |
| `request_key` | `uuid`, PK | Клиентский ключ. Вместе с `actor` идентифицирует запрос. |
| `fingerprint` | `text` | SHA-256 области операции и сериализованного запроса. Выявляет повтор ключа с другими данными. |
| `response` | `jsonb`, NULL | Ответ, сохранённый в той же транзакции, что действие. При точном повторе сервис возвращает его снова. |

### `run_effect`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `run_id` | `uuid`, PK, FK → `runs.id` | Run, результаты которого публикуются. |
| `effect_key` | `text`, PK | Ключ эффекта. Для Git совпадает с псевдонимом репозитория. |
| `wanted_sha` | `text` | Целевой SHA, который должен стать значением ref. |
| `previous_sha` | `text` | Ожидаемый прежний SHA. Пустая строка означает, что ref ещё отсутствовал. |
| `state` | `text` | `PERMITTED` разрешает публикацию, `CONFIRMED` означает, что достигнутый SHA сверен. |

### `run_events`

| Поле | Тип и ограничения | За что отвечает |
| --- | --- | --- |
| `seq` | `bigint`, PK, IDENTITY | Порядковый идентификатор события, генерируемый PostgreSQL. |
| `run_id` | `uuid`, FK → `runs.id` | Run, к которому относится событие. |
| `worker_id` | `text` | Воркер, записавший событие. Для API-действия это может быть входной pod. |
| `incarnation_id` | `uuid` | Инкарнация JVM, записавшей событие. |
| `event` | `text` | Тип события, например `CREATED`, `GATE_ACCEPTED` или `PUBLISH_CONFIRMED`. |
| `detail` | `text`, NULL | Детали события. Шаг отбора воркера содержит JSON с фактическим списком кандидатов и выбранным владельцем. |
| `at` | `timestamptz` | Обычно время по часам БД. Для запроса создания и отбора сохраняется время наблюдения на входном pod. |
| `snapshot` | `jsonb`, NULL | Строки выбранных таблиц, видимые транзакции при записи события. Для входного файла сохраняются размер и хеш. У событий приёма запроса, проверки команды, оценки пула и у записей до введения снимков значение `NULL`. |

Триггер `capture_run_event_snapshot` заполняет снимок перед вставкой. Индекс `lab_run_events_by_run (run_id, seq DESC)` поддерживает чтение истории выбранного Run.
