# План реализации

> План для реализации в отдельной рабочей ветке. При выполнении использовать `subagent-driven-development` или `executing-plans`; пункты ниже отмечать по мере проверки.

## Краткое резюме

Перенести конфигурации External Gate с команды на проект: исходящий адаптер и способ получения результата остаются одной проектной конфигурацией. Для режима Callback выпускать отдельный токен конкретного адаптера, хранить только его хэш и проверять режим гейта при входящем запросе. Расписание проекта сохраняет выбор адаптера для каждого external_gate-узла и передаёт его при каждом запуске. Работа состоит из шести последовательных частей; главный риск — одновременно изменить область выбора адаптера, права и контракт авторизации callback.

## Границы и исходные условия

- В продакшн-БД нет сохранённых конфигураций External Gate, самих гейтов и запусков с ними: перенос данных и поддержка старых значений `callback_api_key_id` не нужны. Но пустота таблицы не гарантирована на dev/demo-базах — `e2e/fixtures/demo-states.mjs` создаёт адаптеры через командный API, и на долгоживущем dev-Postgres строки есть (проверено: 1 адаптер, 3 биндинга, 4 execution). Поэтому changeset шага 1 сам очищает предрелизные строки внешних гейтов перед добавлением `NOT NULL`-колонки; отдельного ручного предусловия нет. **Новый Liquibase changeset для схемы нужен**; уже применённые `103` и `113` не редактировать.
- Поведение уже запущенных Run и миграция ранее сохранённых конфигураций не входят в задачу. Код создания *новых* Run и проверки *новых* привязок должен работать с `project_id`.
- Flow YAML продолжает задавать только `adapter.type`. Публичный callback остаётся адресом конкретного исполнения `/api/external-gates/callback/{runId}/{gateId}`; API управления адаптерами становится проектным.
- При нескольких ACTIVE адаптерах одного типа интерактивный запуск по-прежнему требует `external_gate_bindings`. Расписание сохраняет такую же карту `nodeId → adapterId` при настройке и использует её при каждом запуске. Benchmark сейчас не передаёт выбор и при таком наборе не запускается; его правило выбора остаётся отдельной задачей.

## Архитектурные решения

1. **Идентичность:** `id` остаётся неизменяемым глобально уникальным техническим строковым ключом вида `provider@<32 hex>`; сервер генерирует его сам. Это сохраняет тип FK и используемое в runtime извлечение провайдера из префикса. Второго, пользовательского имени не вводится: человеческая идентичность адаптера — `display_name`, его уникальность переносится с команды на `(project_id, provider_type, display_name)`. Одинаковые display name в разных проектах допустимы. Slug вида `local_name` сознательно не добавляется — у него не было бы потребителя: flow YAML задаёт только `adapter.type`, а биндинги, launch-профили и preflight ссылаются на адаптер исключительно по техническому `id`.
2. **Владение и доступ:** `external_adapter_config.project_id` — обязательный FK на проект. GET/list, мутации и `test-connection` доступны только `ADMIN`/`FLOW_CONFIGURATOR` после проверки проекта; `PRODUCT_OWNER` и остальные командные роли ими не управляют — адаптер это инфраструктурная конфигурация (адрес Jenkins, креды, YAML), а не продуктовая настройка. Сегодня у `PRODUCT_OWNER` такой доступ есть (`canOpenTeamSettings` + свёртка страницы до одного раздела), и он сознательно снимается. При этом общесистемные настройки `PRODUCT_OWNER` продолжает **видеть** read-only, а менять их могут только `ADMIN`/`FLOW_CONFIGURATOR` — это уже обеспечено `settings_edit` на фронте и `requireSettingsEdit` на бэкенде, менять там нечего. Проверка шаблонов сообщений коммитов уже отвергает `PRODUCT_OWNER`, её закрепить регрессионными тестами.
3. **Callback credential:** один токен на проектный адаптер в режиме CALLBACK. Генерировать 32 криптографически случайных байта и отдавать полный токен только в ответе на первое включение CALLBACK или явную ротацию; сохранять только SHA-256 хэш полного токена. Из-за высокой энтропии токена медленный парольный хэш не требуется. Обычный GET/list возвращает только `callback_token_configured` и время выпуска.
4. **Жизненный цикл токена:** инвариант задаётся режимом, а не статусом — `completion_mode = CALLBACK` ⇔ хэш есть. CALLBACK при создании и переходе из POLLING выдаёт новый токен; `CALLBACK→POLLING` удаляет хэш и `issued_at`; `POST .../callback-token/rotate` заменяет его. Обычное редактирование CALLBACK и любые переключения статуса (`ACTIVE↔DISABLED`, `UNVERIFIED`) токен не меняют: колбек неактивного адаптера и так отвергается проверкой статуса в admission, поэтому обнуление хэша при отключении не добавляло бы безопасности, а лишь заставляло бы заново разносить новый токен по секретам внешних job. UI обязан показать новый токен в ответе любой мутации, которая его выпустила.
5. **Авторизация входящего запроса:** обе callback-ручки принимают `Authorization: Bearer hgdcb_<base64url>`; общие API-ключи больше не подходят. Адаптер резолвится по `execution.getAdapterId()` (как в текущем коде), а не поиском по хэшу: токен сам по себе адаптер не адресует, поэтому индекс на `callback_token_hash` не нужен. После разрешения execution и адаптера сначала проверяются формат и хэш токена в постоянное время; отсутствующий адаптер/хэш и неверный токен дают один внешний ответ 401 без раскрытия режима или статуса. Только после успешной аутентификации проверяются `execution.completionMode == CALLBACK`, `adapter.status == ACTIVE`, `run.projectId == adapter.projectId`, соответствие `runId` в generic URL и совместимость `providerType` в provider-specific пути. Отказ до аутентификации ничего не пишет в журнал callback и не меняет состояние гейта.
6. **Передача токена внешней системе:** Jenkins/GitLab получают при запуске URL и ID гейта, но не токен. Пользователь один раз копирует токен в секреты внешней job/pipeline. Хэш-only хранение не позволяет серверу позднее восстановить и автоматически вложить открытый токен в trigger.
7. **Расписание:** выбор привязывается к расписанию и конкретным node ID выбранного flow, а не к проектному default-адаптеру. При сохранении расписания сервер заполняет единственный ACTIVE адаптер каждого типа и требует явный ID при нескольких, затем сохраняет полную карту для всех external_gate-узлов. Новые адаптеры не меняют уже сохранённый выбор. Перед каждым запуском сервер повторно проверяет текущий flow, точное множество external_gate node ID, тип, активность и проект каждого выбранного адаптера. Изменение external_gate-узлов или отключение адаптера дают видимую ошибку настройки без создания Run и без молчаливого выбора другого адаптера; после исправления следующий запуск снова возможен. Для flow без external_gate-узлов карта пуста.

### Контракт API после переноса

```text
POST   /api/projects/{projectId}/external-gates/adapters
GET    /api/projects/{projectId}/external-gates/adapters
GET    /api/projects/{projectId}/external-gates/adapters/{id}
PUT    /api/projects/{projectId}/external-gates/adapters/{id}
DELETE /api/projects/{projectId}/external-gates/adapters/{id}
POST   /api/projects/{projectId}/external-gates/adapters/{id}/test-connection
POST   /api/projects/{projectId}/external-gates/adapters/{id}/callback-token/rotate
```

POST принимает `providerType`, `displayName`, outbound YAML/секрет и параметры завершения, причём `completion_mode` обязателен и задаётся явно (`POLLING`|`CALLBACK`), но **не** принимает технический `id` или общий `callback_api_key_id`. Обычный ответ содержит `id`, `project_id`, `display_name`, `completion_mode`, `callback_token_configured`, `callback_token_issued_at`; ответ мутации дополнительно содержит `callback_token` только когда сервер выпустил новое значение. При ротации возвращается новый токен и метаданные, без старого токена или хэша.

`POST /api/run-schedules`, `PATCH /api/run-schedules/{id}` и ответ `GET /api/run-schedules` получают `external_gate_bindings: { [nodeId]: adapterId }`. Пустой/отсутствующий объект в запросе означает «подставить единственный ACTIVE адаптер для каждого узла»; при нескольких адаптерах одного типа и без выбора сервер возвращает ошибку валидации. В ответе возвращается уже полная сохранённая карта. Для расписания без external_gate-узлов объект пустой.

---

## Шаги реализации

### Шаг 1 — Проектная модель адаптера и схема БД (high)

**Цель:** заменить командное владение и клиентский `type@name` на проектное владение и серверный технический ID.

**Файлы:**

- `backend/src/main/resources/db/changelog/115-external-adapter-project-scope.sql` — новый changeset: сначала одноразовая очистка предрелизных строк внешних гейтов, затем `project_id UUID NOT NULL REFERENCES projects(id)`, проектные unique/index и удаление `team_id` с его индексом/unique. В `run_schedules` добавить nullable `external_gate_bindings_json TEXT` (старые расписания без гейтов читаются как `{}`) и `last_launch_error_code VARCHAR(64)` для видимой ошибки запуска. Бэкфилл адаптеров не нужен и однозначно невозможен: в команде много проектов.
- `backend/src/main/resources/db/changelog/db.changelog-master.yaml` — подключить `115` после `114`.
- `backend/src/main/java/ru/hgd/sdlc/domain/externalgate/ExternalAdapterConfigEntity.java` — `projectId` вместо `teamId`; новых полей идентичности нет.
- `backend/src/main/java/ru/hgd/sdlc/application/externalgate/port/out/ExternalAdapterConfigRepository.java`, `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/externalgate/ExternalAdapterConfigJpaRepository.java`, `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/externalgate/ExternalAdapterConfigRepositoryImpl.java` — `findByProjectId` и `findActiveByProjectIdAndProviderType`.
- `backend/src/test/java/ru/hgd/sdlc/externalgate/ExternalGateContextSmokeTest.java` и новый focused repository test — проверить Liquibase/JPA и ограничения БД на H2.
- `backend/build.gradle.kts` и новый `ExternalAdapterProjectMigrationPostgresTest` — отдельная opt-in задача `postgresMigrationTest` с Testcontainers PostgreSQL (зависимость уже есть), не входящая в основной `test`. Тест проверяет два случая: пустую схему и схему после `114` с предрелизными adapter, binding и execution. Затем применяет текущий master changelog и проверяет очистку, новый `NOT NULL`/FK/unique, nullable поля расписаний и повторный запуск Liquibase. Запускать `cd backend && ./gradlew postgresMigrationTest` там, где доступен Docker; обычный `./gradlew test` остаётся без зависимости от Docker.

**Детали реализации:**

```sql
-- одноразовая очистка предрелизных данных внешних гейтов (порядок обязателен)
DELETE FROM external_gate_execution;   -- external_gate_exchange/_callback уходят каскадом
DELETE FROM run_external_gate_binding;
DELETE FROM external_adapter_config;
DELETE FROM external_gate_secrets;     -- иначе остаётся осиротевший шифротекст
```

```text
id = providerType + "@" + UUID.randomUUID().toString().replace("-", "")
UNIQUE(project_id, provider_type, display_name)
INDEX(project_id, provider_type, status)
```

Порядок удаления проверен на локальном Postgres: `external_gate_execution.binding_id` ссылается на `run_external_gate_binding` без каскада, поэтому executions удаляются первыми; после очистки `ADD COLUMN project_id ... NOT NULL` проходит, а на непустой таблице тот же ALTER падает с `contains null values`. В SQL сохранить глобальный PK и проверку префикса `provider@...`. Изменения модели и всех её потребителей из шага 2 выполнять в одном backend checkpoint, чтобы не оставлять некомпилируемую промежуточную ревизию.

**Зависит от:** нет.

**Проверка:**

- [ ] На пустой тестовой БД Liquibase применяет `115`, `ExternalGateContextSmokeTest` проходит, Hibernate `ddl-auto: validate` не находит расхождений.
- [ ] Два проекта сохраняют адаптеры одного типа с одинаковым `display_name`; повтор внутри одного проекта отклоняется ограничением БД.
- [ ] Отдельный PostgreSQL migration test проходит для пустой и непустой предрелизной схемы: строки внешних гейтов удалены, `NOT NULL`/FK/unique работают, повторный прогон Liquibase не падает. H2 smoke сам по себе этот пункт не закрывает.
- [ ] Переименование `display_name` не меняет технический `id`.

### Шаг 2 — Project API, права и выбор при новом запуске (high)

**Цель:** сервер должен управлять адаптерами и выбирать их строго внутри проекта; расписание должно сохранять полный выбор для своих external_gate-узлов.

**Файлы:**

- `backend/src/main/java/ru/hgd/sdlc/application/authz/AuthorizationService.java` — `requireProjectExternalGateManage(projectId, user)`: существующий проект + `ADMIN`/`FLOW_CONFIGURATOR`; не использовать один `requireProjectEdit`, который допускает командных пользователей.
- `backend/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalAdapterConfigService.java` — `CreateCommand(projectId, providerType, displayName, ...)` без клиентского `id`, серверная генерация ID, проектные list/get/update/delete/test; проверка конфликта `display_name` с сохранением очистки outbound-секрета при неудачной вставке; поправить сообщение `Adapter already exists (id or team display name)`. В `get(id)` заменить `ValidationException` на `NotFoundException`: `GlobalExceptionHandler` отдаёт для них 400 и 404, поэтому сейчас «адаптера нет» и «адаптер чужого проекта» различимы снаружи по коду ответа — после замены оба случая дают одинаковый 404.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/externalgate/ExternalGateAdapterController.java` — `/api/projects/{projectId}/external-gates/adapters`; убрать клиентский `id` из POST, вернуть `project_id`, `display_name` и технический `id`; для GET/PUT/DELETE/test/rotate сверять `entity.projectId` с path projectId до действия.
- `backend/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGatePreflightService.java` — искать ACTIVE адаптеры по полученному `projectId`; guard `teamId == null` становится лишним (`project_id` проверяется на входе), а javadoc про «адаптеры команды» переписать на проект. Авторизацию `requireLaunchFromRunConsole` не менять.
- `backend/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateBindingService.java` — auto и explicit выбор только из `run.projectId`; чужой адаптер отклонять, даже если проекты в одной команде. Вместе с `resolveTeamByProject` уходит и зависимость `projectRepository` — она нужна была только для получения команды: убрать из конструктора и тестовых сборок. Вынести разрешение одного узла в общий метод, чтобы сохранение расписания и запуск Run применяли одинаковые правила типа, статуса и проекта.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java` — в prevalidation передавать `project.getId()`, а не `getTeamId()`.
- `backend/src/main/java/ru/hgd/sdlc/application/project/service/ProjectLaunchProfileService.java` — для будущих привязок проверять `adapter.projectId`, а не команду; миграции данных профилей нет.
- Новый `backend/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateScheduleBindingService.java` — тем же способом, что `RunLifecycleService`, загрузить опубликованную версию flow и по `projectId` получить external_gate-узлы, проверить присланные node ID, разрешить единственный ACTIVE адаптер для каждого узла без выбора, потребовать explicit ID при нескольких и вернуть полную карту. При повторной проверке перед запуском требовать точного совпадения набора node ID с сохранённой картой: добавление, удаление или переименование узла требует обновить расписание. Смена типа узла и отключение/перенос адаптера также дают ошибку; новый адаптер не подменяет сохранённый ID. Ошибки возвращать типизированным исключением с `errorCode` для API и поля `last_launch_error_code`, без извлечения кода из текста сообщения.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunScheduleCommand.java`, `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java`, `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/{RunScheduleController,RunScheduleRestMapper}.java` — провести `external_gate_bindings` через request, команду, `external_gate_bindings_json` и response. Ответ показывает полную сохранённую карту; `last_launch_error_code` отдавать отдельно от `last_run_status`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java` — на create/update сохранить полную карту после серверной проверки, на `resume` и `triggerNow` проверять её ещё раз, при cron-dispatch проверять перед `createRun` и передавать карту последним аргументом `CreateRunCommand` вместо текущего `Map.of()`. При устаревшей карте Run не создавать; записать `last_run_status=failed_to_create` и структурный `last_launch_error_code` (`EXTERNAL_GATE_FLOW_CHANGED`, `EXTERNAL_ADAPTER_MISSING` или `EXTERNAL_ADAPTER_CHOICE_INVALID`), очистить ошибку после успешного запуска. Для иных сбоев `createRun`, в том числе гонки после preflight, использовать общий код `SCHEDULE_RUN_CREATE_FAILED`, не парсить текст исключения. Старый `last_run_id` может оставаться ссылкой на предыдущий успешный Run, поэтому UI не должен представлять его как результат неудачной попытки.
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScheduleServiceTest.java` и focused REST test расписаний — сохранить/прочитать карту, проверить передачу в `CreateRunCommand`, права, повторную проверку перед запуском и отсутствие Run при устаревшем выборе.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/externalgate/ExternalGateRunController.java` — удалить список `/api/team-settings/teams`: его единственный клиент — `frontend/src/domains/platform/settings/api/externalGatesApi.ts:64`, который уходит в шаге 5.
- `backend/src/main/java/ru/hgd/sdlc/application/authz/AuthorizationService.java` и `backend/src/test/java/ru/hgd/sdlc/externalgate/TeamSettingsAuthorizationTest.java` — после переноса `requireTeamSettingsView/Edit` и `listSettingsManageableTeams` остаются без вызовов (их единственные потребители — два изменяемых здесь контроллера): удалить вместе с тестовым классом, а не оставлять мёртвыми.

**Детали реализации:**

```java
Project project = authorizationService.requireProjectExternalGateManage(projectId, user);
ExternalAdapterConfigEntity adapter = configService.get(adapterId);
if (!adapter.getProjectId().equals(project.getId())) {
    throw new NotFoundException("Adapter not found: " + adapterId);
}
```

Не принимать `teamId` из клиента как доказательство владения. Ошибки `EXTERNAL_ADAPTER_MISSING` и `CHOICE_INVALID` должны говорить о проекте и проектных настройках. Старый team CRUD удалить в том же релизе: по условию использования нет. Для расписания серверная проверка обязательна даже при скрытом/отсутствующем UI-поле: API-клиент не может привязать чужой проект или пропустить выбор при неоднозначности. Неизменная полная карта в расписании означает, что второй ACTIVE адаптер после создания расписания не меняет его поведение. Обычные интерактивные запуски продолжают auto-single выбор на момент старта.

**Зависит от:** шаг 1.

**Проверка:**

- [ ] `ExternalGateBindingServiceTest`: auto выбор видит только текущий проект; explicit ID соседнего проекта той же команды отвергается.
- [ ] `ExternalGatePreflightAuthorizationTest`: в ответе только адаптеры запрошенного проекта.
- [ ] Расписание с одним ACTIVE адаптером для узла сохраняет его ID автоматически; добавление второго ACTIVE позже не меняет сохранённую карту. Два external_gate-узла одного типа могут хранить разные ID; при нескольких адаптерах без выбора create/update возвращает 400.
- [ ] Запуск по cron и `triggerNow` передаёт карту в Run. Чужой проект, отключённый/удалённый адаптер, новый/удалённый/переименованный узел и смена типа flow отклоняются до создания Run; ошибка видна в ответе расписания. После исправления карты успешный запуск очищает ошибку.
- [ ] REST integration: чужой project path для GET/PUT/DELETE/test даёт 404/403 без утечки YAML/секрета, причём несуществующий и чужой `id` отвечают **одинаково** (404, одинаковое тело) — существование адаптера в другом проекте по ответу не определяется; `PRODUCT_OWNER` и `TEAM_MEMBER` не могут управлять адаптером; оператор может.
- [ ] `ProjectControllerTest`: `PRODUCT_OWNER` получает 403 на PUT/DELETE publication templates и PATCH commit settings; существующую серверную логику шаблонов не расширять.

### Шаг 3 — Выпуск и ротация отдельного callback-токена (high)

**Цель:** убрать зависимость callback от общих API-ключей и хранить только хэш токена адаптера.

**Файлы:**

- `backend/src/main/resources/db/changelog/116-external-gate-callback-token.sql` и `db.changelog-master.yaml` — удалить `callback_api_key_id` из `external_adapter_config`, добавить `callback_token_hash VARCHAR(64)` (hex SHA-256 — ровно 64 символа), `callback_token_issued_at` и CHECK строго по режиму: `completion_mode = 'CALLBACK'` ⇒ хэш не NULL, `POLLING` ⇒ хэш NULL. Статус в CHECK не участвует — иначе легальный переход `DISABLED→UNVERIFIED` упал бы с `DataIntegrityViolation`. Не править уже применённый `113`.
- `backend/src/main/java/ru/hgd/sdlc/domain/externalgate/ExternalAdapterConfigEntity.java` — новые поля, удалить `callbackApiKeyId`.
- Новый `backend/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateCallbackTokenService.java` — генерация, SHA-256, проверка формата и постоянное время сравнения.
- `backend/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalAdapterConfigService.java` — возвращать результат мутации `(adapter, callbackTokenOnce)`; выпускать хэш при create CALLBACK и `POLLING→CALLBACK`, очищать при `CALLBACK→POLLING`, при смене статуса не трогать. Удалить `normalizeCompletionMode`: на create `completion_mode` обязателен, его отсутствие — `ValidationException`, а не неявный вывод режима из наличия completion-полей (в `update` `null` по-прежнему значит «не менять»). Здесь же убрать зависимость `apiKeyRepository` и метод `normalizeCallbackApiKey`: конструктор меняется — поправить все тестовые сборки сервиса. Существующую проверку «CALLBACK требует непустой `public-base-url`» сохранить. В `create` и `update` закончить всю валидацию до записи outbound-секрета в `SecretStore`; при любой ошибке сохранения, включая конфликт имени и optimistic locking, удалить новый секрет, а прежний ref оставить пригодным. Сейчас `update` записывает секрет до `validateCompletionModeAvailability`, поэтому ошибка валидации оставляет осиротевший секрет.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/externalgate/ExternalGateAdapterController.java` — `POST /{id}/callback-token/rotate`, `callback_token` только в ответе, где он выпущен; GET/list — только `callback_token_configured` и `callback_token_issued_at`; для ответа с открытым токеном `Cache-Control: no-store`.
- `backend/src/test/java/ru/hgd/sdlc/externalgate/ExternalAdapterConfigCompletionTest.java`, `ExternalAdapterConfigServiceSecretLifecycleTest.java` — новый жизненный цикл и отсутствие plaintext в entity/repository. Тест `nullsDefaultToPollingWithCanonicalTimeouts` заменить на проверку отказа: пустой `completion_mode` больше не даёт POLLING по умолчанию. Таймаут/интервал свои дефолты (2700/10) сохраняют.

**Детали реализации:**

```java
byte[] random = new byte[32];
secureRandom.nextBytes(random);
String token = "hgdcb_" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
String hash = HexFormat.of().formatHex(sha256(token.getBytes(StandardCharsets.UTF_8)));
// token возвращается один раз; в entity сохраняется только hash.
```

Режим на create приходит явно, поэтому выпуск токена привязан именно к нему: прежнее правило «есть `completion_timeout_seconds` без режима ⇒ CALLBACK» убирается, иначе такой POST вставил бы CALLBACK без хэша и упал бы на новом CHECK как 500. На create CALLBACK и на `POLLING→CALLBACK` выдавать новый токен; на `CALLBACK→POLLING` очищать хэш и `issued_at`. Переключения статуса (`ACTIVE↔DISABLED`, `UNVERIFIED`) и обычное редактирование YAML/имени/таймаута токен не меняют — после повторного включения внешняя job продолжает работать прежним токеном. После потерянного HTTP-ответа получить прежнее открытое значение нельзя — пользователь запускает ротацию. Не помечать reveal-эндпоинты `@Idempotent`: механизм хранит сериализованный ответ в `IdempotencyRecord`.

**Зависит от:** шаги 1–2.

**Проверка:**

- [ ] Хэш в БД отличается от токена; GET/list, YAML, журналы и outbound trigger не содержат plaintext. Аудит выпуска/ротации в этой задаче осознанно не делается: `audit_events.run_id NOT NULL`, то есть сток только в run-контексте, а отдельного механизма для операций над конфигурацией нет.
- [ ] `ACTIVE→DISABLED→ACTIVE` сохраняет прежний хэш и нового токена не выпускает; `CALLBACK→POLLING` очищает хэш, обратный переход выпускает новый.
- [ ] Ротация делает старый токен недействительным, новое значение показывается один раз.
- [ ] Успешный и неуспешный create/rotate не оставляют адаптер в CALLBACK без пригодного хэша; optimistic locking не допускает тихого перезаписывания параллельной ротации.
- [ ] Невалидный update с новым outbound-секретом не вызывает запись в `SecretStore`; ошибка сохранения/optimistic locking после записи удаляет новый секрет и не удаляет прежний.
- [ ] Ответ с `callback_token` содержит `Cache-Control: no-store` и не проходит через `@Idempotent`.
- [ ] POST без `completion_mode` отклоняется с 400; CALLBACK-адаптер без пригодного хэша не создаётся ни одним путём.

### Шаг 4 — Проверка входящего callback (high)

**Цель:** обе публичные ручки принимают только токен своего проектного адаптера и только для CALLBACK-гейта.

**Файлы:**

- `backend/src/main/java/ru/hgd/sdlc/application/externalgate/service/ExternalGateCallbackService.java` — общий `admission`: execution → адаптер по `execution.getAdapterId()` → проверка токена → run и проверки режима, статуса, владения проектом; отвергать `ApiKey`/Bearer; в provider-specific пути сверять path `providerType` с execution. Поиска адаптера по хэшу токена нет — индекс на `callback_token_hash` не нужен. Generic path `runId` сверять с execution после проверки токена; до неё не раскрывать статус или принадлежность известного gate ID.
- Там же удалить ставшие мёртвыми `ApiKeyAuth`, остаточный `hexToBytes` с висящим комментарием про constant-time сравнение и неиспользуемую перегрузку `journalLateCallback(execution, dedupeKey, reason)`.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/externalgate/ExternalGateCallbackController.java` — передавать raw `Authorization`, убрать параметры `apiKeyPrincipal` и `toApiKeyAuth` из обеих ручек; лимит тела и существующий ответ 202 сохранить.
- `backend/src/main/java/ru/hgd/sdlc/bootstrap/SecurityConfig.java` — публичный маршрут остаётся `permitAll`; фактическая проверка токена выполняется в service.
- `backend/src/test/java/ru/hgd/sdlc/externalgate/ExternalGateCallbackServiceTest.java` и focused MockMvc test — контракт двух ручек и цепочки фильтров.

**Детали реализации:**

```java
// adapter уже получен по execution.getAdapterId(): токен адаптер не адресует
if (adapter == null || adapter.getCallbackTokenHash() == null
        || !tokenService.matches(header, adapter.getCallbackTokenHash())) reject(401);
if (execution.getCompletionMode() != ExternalGateCompletionMode.CALLBACK) reject(409);
if (adapter.getStatus() != ExternalAdapterStatus.ACTIVE) reject(403);
if (!run.getProjectId().equals(adapter.getProjectId())) reject(403); // инвариант владения
// Затем проверить runId/providerType из выбранного URL и terminal/deadline.
```

`ApiKeyAuthFilter` для внешнего API запуска Run оставить: новый заголовок `Callback` он не аутентифицирует. Дедупликацию и правила terminal/deadline сохранить после успешной авторизации. Авторизационный отказ не должен писать terminal callback и менять состояние гейта.

**Зависит от:** шаг 3.

**Проверка:**

- [ ] Верный токен адаптера проекта принимает callback в режиме CALLBACK; чужой проект/адаптер, старый токен, `ApiKey`, отсутствующий хэш и POLLING получают отказ. Для неизвестного/чужого адаптера, неверного заголовка и отсутствующего хэша внешний ответ одинаковый 401; режим, статус и несовпадение `runId` не раскрываются до успешной проверки токена.
- [ ] Отказ не создаёт terminal transition; дубликат авторизованного callback по-прежнему даёт идемпотентный 202.
- [ ] Неверный `providerType` в provider-specific URL отклоняется.

### Шаг 5 — Настройки проекта и диалог с вкладкой Callback (medium/high)

**Цель:** управлять адаптером и его callback в контексте текущего проекта, включая однократное раскрытие токена, и выбирать адаптеры при настройке расписания.

**Файлы:**

- Перенести `frontend/src/domains/platform/settings/{api/externalGatesApi.ts,hooks/useExternalGates.ts,ui/ExternalGatesSection.tsx,lib/adapterYamlSchemas.ts}` и связанные тесты в соответствующие `frontend/src/domains/project/settings/{api,hooks,ui,lib}`; API/hook получают только `projectId`, без списка команд. Удалить ставший ненужным `useCallbackApiKeys.ts` и его export, а также поля `callback_api_key_id`/`callbackApiKey` из типов и тел запросов. Проп `readOnly` у секции тоже уходит: он существовал ради платформенной страницы, где секцию видели неоператоры, а в проекте она рендерится только операторам. Не импортировать оформление `SettingSection` из платформенного домена: использовать существующие примитивы страницы проекта.
- `frontend/src/domains/project/settings/hooks/useProjectSettings.ts` и `ui/ProjectSettingsPage.tsx` — раздел External Gates; показывать только при `settings_edit` (ADMIN/FLOW_CONFIGURATOR), хотя сам маршрут открыт другим редакторам проекта.
- `frontend/src/domains/platform/settings/ui/SettingsPage.tsx`, `lib/settingsDefaults.ts` (запись `'External Gates'` в `SETTINGS_SECTIONS`), `frontend/src/shared/rbac/roleModel.ts` + реэкспорт в `frontend/src/shared/index.ts`, `frontend/src/shared/i18n/locales/{ru,en}.json` (`settingsPage.sectionExternalGates`, `…Desc`) — убрать платформенный раздел вместе со всей машинерией `canOpenTeamSettings`/`externalGatesOnly`/`canManageExternalGates`, которая существует только ради него. Роут `/settings` и пункт меню **не** закрывать: `PRODUCT_OWNER` должен и дальше открывать страницу и видеть общесистемные разделы — после удаления свёртки он попадает в общую ветку, где всё уже read-only через `isReadOnlySettings` (`settings_edit`), MCP — через `isReadOnlyMcpSettings`, а журнал сервера скрыт как ADMIN-only. Обновить `frontend/src/app/appMisc.test.tsx`, где зафиксированы права по ролям.
- Новый компонент однократного показа токена в `frontend/src/domains/project/settings/ui/` — использовать UX существующего `NewKeyRevealModal.tsx`. После успешного create с `completion_mode=CALLBACK` сразу открыть окно с полным `callback_token` из ответа POST, кнопкой «Копировать» и явным подтверждением сохранения токена во внешнем Jenkins/GitLab. То же окно открывать после перехода `POLLING→CALLBACK` и Rotate; при создании POLLING не открывать. После закрытия/смены проекта очищать plaintext из состояния компонента; повторное открытие адаптера показывает только факт настройки и дату выпуска.
- `frontend/src/shared/i18n/locales/{ru,en}.json`, `frontend/src/domains/runtime/run-launch/ui/ExternalGateSection.tsx` — тексты и показ `display_name` вместо случайного технического ID (сам ID остаётся значением выбора).
- `frontend/src/domains/runtime/schedule/{api/schedulesApi.ts,model/types.ts,hooks/useScheduleForm.ts,hooks/useScheduleList.ts,ui/ScheduleFormSection.tsx,ui/ScheduleColumns.tsx}` — провести `external_gate_bindings` через форму, API и сохранённую запись. После выбора проекта и flow запрашивать существующий `/api/runs/external-gate-preflight`: единственный ACTIVE адаптер показывать как автоматически выбранный, при нескольких показывать обязательный Select для каждого node ID, при нуле блокировать сохранение с объяснением. Сохранённый выбор восстанавливать при редактировании; при смене проекта/flow очистить несовместимые ID, не принимать запоздалый preflight прежней пары. Показывать `display_name`, хранить технический ID. `ScheduleColumns` должен показывать `failed_to_create` и `last_launch_error_code` независимо от наличия `last_run_id`; при ошибке не делать ссылку на предыдущий успешный Run (сейчас без `last_run_id` колонка показывает только «—»).
- `frontend/src/domains/runtime/schedule/schedule.test.tsx` и focused тесты формы/API — проверить обязательный выбор, отправку и восстановление карты, смену проекта/flow, запоздалый preflight и видимую ошибку запуска без `last_run_id`.
- `frontend/src/domains/runtime/run-detail/ui/ExternalGatePanel.tsx` (`<code>{execution.adapter_id}</code>`) и `frontend/src/domains/project/settings/ui/LaunchProfilesSection.tsx` (`{binding.node_id} → {binding.adapter_id}`) — эти места тоже начнут показывать случайный hex: добавить `display_name` в представления `/api/runs/{runId}/external-gates` и `BindingHealth` (`ProjectLaunchProfileService`) и показывать его вместо ID.
- Тесты: `ExternalGatesSection.test.tsx`, `ProjectSettingsPage.test.tsx`, маршрут/права в `frontend/src/app`, тест селектора запуска.

**Детали реализации:**

```text
Диалог: общие поля (тип, display name, режим, статус)
  ├─ «Исходящий вызов»: YAML, write-only secret, test connection
  └─ вторая вкладка по режиму:
       «Polling»: интервал и таймаут
       «Callback»: таймаут, шаблон URL, контракт тела,
                   состояние токена и Rotate
```

Это один `Form` и один payload адаптера; скрытые вкладки должны быть смонтированы для валидации перед submit. `completion_mode` в payload обязателен — в типах транспорта он перестаёт быть опциональным, значение всегда берётся из поля режима, а не домысливается по наличию таймаута. `callback.contextPlacement` для Jenkins оставить единственным advanced-полем YAML и явно указать это на вкладке Callback, чтобы не создавать второй источник того же значения. Показывать шаблон `/api/external-gates/callback/{runId}/{gateId}` с эффективным `public-base-url`, который отдаёт сервер (CALLBACK уже запрещён при пустом `public-base-url`, а реальный адрес собирает `ExternalGateTxService.genericCallbackUrl`), и объяснять, что полный URL передаётся внешней job/pipeline при запуске; не строить адрес из `window.location.origin`. Сначала сохранить mutation response и показать из него новый токен в окне копирования, затем обновить список; текущие create/update/toggle обработчики не должны выбрасывать response. Переключение статуса токен не выпускает и окно не открывает. При активации второго адаптера того же provider в проекте указать, что новые расписания с этим flow требуют выбора, существующие сохраняют прежний ID, а benchmark без выбора не запустится.

**Зависит от:** шаги 2–4.

**Проверка:**

- [ ] Одинаковый `display_name` в двух проектах показывается и сохраняется независимо; смена `projectId` очищает старый список/токен и игнорирует запоздалый ответ прежнего запроса.
- [ ] Submit с первой вкладки проверяет обязательные callback-поля; после повторного открытия нет plaintext и нет запроса глобального списка API-ключей.
- [ ] После create в режиме CALLBACK, перехода в CALLBACK и Rotate окно открывается из mutation response и позволяет скопировать токен; после create в POLLING и переключения статуса оно не открывается. Закрытие окна и смена проекта удаляют plaintext из состояния компонента, а повторный GET его не возвращает.
- [ ] `PRODUCT_OWNER` не видит раздел External Gates ни на платформенной странице, ни в проекте, и не может дёрнуть проектный API напрямую; при этом он открывает `/settings`, видит общесистемные разделы и ни одного активного контрола записи, а `PUT /api/settings/runtime` отвечает ему 403. `TEAM_MEMBER` видит обычные настройки проекта, но не External Gates.
- [ ] В форме расписания один ACTIVE адаптер выбран и показан автоматически; при нескольких выбор обязателен для каждого gate-узла, при нуле сохранение блокируется. Редактирование восстанавливает карту, смена проекта/flow очищает старые ID, запоздалый preflight не перезаписывает новую форму.
- [ ] Ошибка запуска из-за изменённых external_gate-узлов или недоступного адаптера видна в списке расписаний с `last_run_id` и без него; предыдущий успешный Run не выдаётся за результат неудачной попытки. Второй ACTIVE адаптер не меняет уже сохранённый выбор. Отдельное предупреждение об ограничении остаётся только для benchmark.

### Шаг 6 — Интеграция, документация и итоговая проверка (medium)

**Цель:** проверить общий сценарий проекта, расписания с External Gate и удалить устаревшие командные/ApiKey контракты.

**Файлы:**

- `e2e/tests/external-gate-team-selection.spec.ts` — заменить командные сценарии двумя проектами одной команды, одинаковым `display_name` и проверкой выбора только своего адаптера.
- `e2e/tests/external-gate-jenkins.spec.ts` — новый project API, dedicated Callback token, режим CALLBACK/POLLING.
- Целевой e2e сценарий расписания с external_gate: создать проектный адаптер и расписание с закреплённым `external_gate_bindings`, вызвать `/api/run-schedules/{id}/trigger`, убедиться, что Run получил именно этот adapter ID, и дождаться завершения Run. После появления второго ACTIVE адаптера того же типа повторный запуск расписания должен сохранить прежний выбор; интерактивный запуск без explicit binding по-прежнему требует выбора.
- `e2e/fixtures/demo-states.mjs` — фикстура бьёт в `/api/teams/{teamId}/external-gates/adapters` и сама назначает `id`: перевести на проектный путь и на `id` из ответа, иначе финальная проверка «обращений к командному пути нет» не выполнится.
- `docs/spec/execution/external_gate/{spec,design}.md`, `docs/user-guide/reference/{api-and-webhooks,runtime-settings}.md` и документация расписаний — проектный scope, выпуск токена один раз, ручная установка в Jenkins/GitLab, новые маршруты и роли, сохранённый выбор адаптера для каждого gate-узла расписания и поведение при изменении flow/отключении адаптера. Отдельно описать, что benchmark по-прежнему не передаёт выбор при нескольких ACTIVE адаптерах.
- Удалить или исправить устаревшие комментарии про одноразовый bearer/API key в callback service/controller/execution и подсказки `Team Settings → External Gates`.

**Зависит от:** шаги 1–5.

**Проверка:**

- [ ] `cd backend && ./gradlew test` — полный backend suite проходит.
- [ ] `cd frontend && npm test && npm run typecheck && npm run build` — тесты, типы и сборка проходят.
- [ ] Целевые e2e External Gate проходят в доступном окружении; если окружение недоступно, это фиксируется отдельно с причиной и пройденными локальными проверками.
- [ ] Целевой e2e расписания подтверждает закреплённый adapter ID и повторный запуск после появления второго ACTIVE адаптера; backend тесты отдельно проверяют устаревшую карту и отсутствие созданного Run.
- [ ] Поиск по коду не находит рабочих обращений к `/api/teams/{teamId}/external-gates/adapters` и `callback_api_key_id`.

---

## Риски и способы их снижения

| Риск | Вероятность | Влияние | Снижение |
| --- | --- | --- | --- |
| Глобальный `id = type@name` создаст коллизию между проектами | высокая без шага 1 | блокирует настройку | Серверный случайный `provider@<32 hex>` + `UNIQUE(project_id, provider_type, display_name)`. |
| Миграция упадёт на непустой таблице (`ADD COLUMN ... NOT NULL`) | высокая на dev/demo | не стартует приложение | Changeset сам удаляет предрелизные строки внешних гейтов в порядке FK; отдельный повторяемый PostgreSQL migration test проверяет пустую и непустую схему, ограничения и повторный запуск Liquibase. |
| Открытый callback-токен попадёт в кэш, аудит или идемпотентную запись | средняя | высокая | `Cache-Control: no-store`, не использовать `@Idempotent`, тест на отсутствие plaintext вне one-time ответа. |
| Пользователь потеряет ответ с единственным открытым токеном | средняя | средняя | Явная ротация, одноразовое окно копирования и подсказка о невозможности повторного показа. |
| Раздел открыт командным редакторам, хотя backend разрешает только операторам | средняя | средняя | Section-level `settings_edit`, отдельная серверная проверка роли и проекта, тесты 403. |
| Callback сможет завершить POLLING-гейт или чужой проект | высокая в текущем коде | высокая | Общий admission с проверкой режима, проекта, адаптера и хэша до любых переходов. |
| Расписание начинает выбирать другой адаптер после появления второго ACTIVE или изменения flow | средняя без сохранённой карты | высокая | При настройке сохранить полную карту `nodeId → adapterId`; перед каждым запуском проверять её без автоматической замены, ошибку показывать в списке расписаний. |
| Несколько ACTIVE адаптеров типа не дают benchmark выбрать нужный адаптер | существующее ограничение | средняя | Явное предупреждение в UI/документации; правило выбора benchmark вынести в отдельную задачу. |

## Критические точки

1. **Schema/API/runtime cutover должен выходить одним релизом.** Новый проектный API без смены `ExternalGateBindingService` оставит фактическое командное разделение.
2. **Токен показывается только один раз.** Это свойство определяет формат mutation response и поведение UI; ни обычный update, ни переключение статуса не должны ротировать ключ.
3. **Роль PRODUCT_OWNER уже запрещена для редактирования commit templates.** Нужны регрессионные тесты, а не изменение общего маршрута настроек проекта. Отдельно: у `PRODUCT_OWNER` забирается управление адаптерами, но не чтение общесистемных настроек — удаление раздела не должно превратиться в закрытие страницы `/settings`.
4. **Расписание сохраняет полный выбор.** При единственном ACTIVE адаптере ID закрепляется при настройке; новый адаптер не меняет будущие запуски. При изменении external_gate-узлов flow или недоступном адаптере расписание сообщает ошибку и не создаёт Run до повторного сохранения корректной карты.

## Оценка

Ориентир — **10–14 рабочих дней**: проектный backend/schema/выбор 3–4 дня, сохранение выбора в расписании и проверка запуска около 2 дней, dedicated callback token и admission 2–3 дня, frontend 2–3 дня, интеграционные тесты и документация 1–2 дня. Сохранённых конфигураций в проде нет, поэтому здесь нет работы по backfill или совместимости сохранённых секретов — только одноразовая очистка предрелизных строк внутри changeset.

## Итоговые критерии готовности

- [ ] Адаптер хранит `project_id`; два проекта одной команды могут иметь адаптеры одного типа с одинаковым `display_name` без общей конфигурации.
- [ ] Создание Run, preflight и explicit binding не выбирают адаптер соседнего проекта.
- [ ] Расписание проекта сохраняет полную карту `nodeId → adapterId`, автоматически закрепляет единственный ACTIVE адаптер и требует выбор при нескольких; cron и `triggerNow` запускают Run с этой картой. Новые адаптеры не меняют сохранённый выбор, а устаревший flow или недоступный адаптер дают видимую ошибку без создания Run.
- [ ] Только `ADMIN`/`FLOW_CONFIGURATOR` управляют проектными External Gates и меняют общесистемные настройки; `PRODUCT_OWNER` не управляет адаптерами, по-прежнему не редактирует шаблоны сообщений коммитов, но сохраняет read-only доступ к общесистемным настройкам.
- [ ] `completion_mode` задаётся только явно: ни один путь создания адаптера не выводит CALLBACK из наличия completion-полей.
- [ ] Callback-токен генерируется для адаптера проекта, в БД остаётся только хэш, plaintext доступен лишь в one-time ответе.
- [ ] Callback принимается только для своего адаптера/проекта и только при `completion_mode=CALLBACK`; общие API-ключи его не авторизуют.
- [ ] Диалог адаптера содержит отдельную вкладку Callback и показывает новый токен после create, перехода в CALLBACK и rotate; переключение статуса токен не меняет.
- [ ] Backend tests, frontend tests, typecheck, build и целевые e2e прошли или ограничения e2e окружения явно зафиксированы.
