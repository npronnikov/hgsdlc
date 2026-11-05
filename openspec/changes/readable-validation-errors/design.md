# Design

## Context

Мотивация и scope определены в `proposal.md`; observable contracts — в четырёх delta specs. Это cross-cutting изменение backend/frontend/API с требованиями безопасности и аддитивной миграции, поэтому design обязателен.

Наблюдения по текущему коду:

- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/GlobalExceptionHandler.java` различает доменные исключения, но не ожидаемые persistence/protocol failures. `MethodArgumentNotValidException` даёт `{field: message}`, доменная validation — `details.errors`, остальные parsing failures теряют path.
- `domain/shared/ValidationException.java` несёт message и необязательный `List<String>`; `application/shared/content/JsonSchemaValidator.java` оставляет только первое schema message.
- Flow/skill/subagent save используют application services, import идёт отдельно через `application/settings/CatalogValidationService.java` и `CatalogUpsertService.java`. Проверенный frontmatter не всегда является источником фактически сохраняемой metadata.
- `frontend/src/shared/api/request.ts` сохраняет code/status/string errors, но не field details; blob читает ошибку как текст, JSON fallback может повторно читать body. Тесты `request.test.ts` явно закрепляют строку `code: message`.
- `shared/ui/notifications.ts` переводит только списки, обрезает reason до 100 символов и список до 10. Skill/default catalog save заменяет неизвестный message fallback; flow save использует другой путь. Ошибки query, metadata и публикации поэтому отображаются неоднородно.
- `RunScheduleService.launchAndMark` поглощает RuntimeException; trigger возвращает schedule, а `useScheduleList` считает любой resolved request успехом. `BenchTaskService.parseTaskDir` пишет warn и возвращает null; tasks-dir PUT отвечает 204. Repair уже имеет partial result, но item errors содержат сырой `ex.getMessage()`.
- Ограничения колонок определяются действующими Liquibase migrations, а не только JPA annotations. Например, unique index MCP secret binding удалён миграцией `089-mcp-secret-history.sql`: его нельзя ошибочно объявлять актуальной причиной 500.
- Основные тесты используют JUnit/MockMvc/H2 и Vitest. В `backend/build.gradle.kts` уже есть opt-in `postgresMigrationTest` и PostgreSQL-specific tests; этот актуальный код уточняет устаревшую заметку AGENTS про отсутствие использования Testcontainers. Новый обязательный Docker dependency для обычного `test` не вводится.

Аудит был статическим, не runtime reproduction. Число 945 `new ValidationException` — число construction sites, а не дефектов; общее несовпадение текста с regex также не доказывает отсутствие отдельного UI handler. Матрица ниже определяет конкретные acceptance fixtures вместо массовой механической замены исключений.

## Goals / Non-Goals

**Goals:**
- Разделить сбор нарушений, REST-проекцию, безопасную классификацию и UI presentation.
- Переиспользовать ограничения между путями записи и проверять именно нормализованное/производное значение, без усечения входа.
- Закрыть каждый пункт матрицы тестом, сохраняя старые consumers и recovery behavior.
- Дать UI полную доступную диагностику и достоверный operation outcome.

**Non-Goals:**
- Не вводить новую платформу форм, новый role registry или обязательную backend-локализацию всех текстов.
- Не считать всякий NPE/IllegalArgumentException/persistence exception пользовательской ошибкой.
- Не повышать лимиты колонок, не переписывать старые миграции, snapshots, версии и idempotent receipts.
- Не менять успешные list endpoints на новый incompatible response shape; не переписывать ACP in-band errors.

## Decisions

### 1. Additive violation model and compatibility projection

Добавить immutable domain-shared `ValidationViolation` с `code`, `location`, `path`, `message`, `params` и расширить `ValidationException` без удаления прежних конструкторов. Domain model не зависит от Spring/Jackson. Collector и переиспользуемые constraints находятся в application shared validation; REST adapter сериализует wire representation.

Пример нового ответа:

```json
{
  "status": "error",
  "error": {
    "code": "validation_error",
    "message": "description must be at most 1024 characters",
    "details": {
      "violations": [{
        "code": "max_length",
        "location": "body",
        "path": "/flow_yaml/description",
        "message": "description must be at most 1024 characters",
        "params": {"max": 1024}
      }]
    }
  }
}
```

- `error.code` остаётся совместимым (`validation_error`, `conflict` или текущий специальный code); rule code вложен в violation, а не заменяет публичный код.
- `message` — первая безопасная причина; старый string-list остаётся `details.errors`. Bean Validation дополнительно сохраняет legacy field map, но новый список не перезаписывает несколько ошибок одного поля и включает global/object errors.
- Read-only `/api/flows/validate` сохраняет HTTP success с `{valid, errors, normalized_assignments}` для невалидного YAML и добавляет `violations` в data. Malformed HTTP body остаётся 400. Эти две формы проверяет один frontend decoder для violations.
- JSON Pointer использует wire names (`/repositories/1/repo_url`, `/files/0/path`, `/flow_yaml/nodes/2/id`), escaping `~0/~1`; location отделяет query/header (`/cursor`, `/Idempotency-Key`). У operation error без поля path пустой.
- Базовые rule codes: `required`, `max_length`, `max_bytes`, `invalid_type`, `invalid_format`, `invalid_value`, `invalid_path`, `invalid_text`, `reference_not_found`, `duplicate`, `version_conflict`, `state_conflict`, `validation_failed`. Специальные graph/frontmatter/publication rules получают стабильные коды там, где нужен отдельный перевод; неизвестный legacy rule получает `validation_failed` с безопасным message, не выдуманным path.
- Params — allowlist (`max`, `min`, `unit`, `expected_type`, безопасные allowed values/public node IDs). `rejectedValue`, snippets документа, токены и тексты SQL запрещены.

Альтернатива: заменить `details.errors` массивом объектов или дать каждому тексту новый top-level code. Отклонена из-за существующих tests/consumers и контрактов специальных кодов.

### 2. One boundary policy per resource, not ORM annotations as validation

Собрать именованные constraints для ресурсов в application validators и использовать их в save/publish/import. Поля, генерируемые в сервисе (canonical name, secret binding key, разрешённый runtime artifact path/key), проверяются после генерации и до первого соответствующего side effect. На зависимых этапах ошибка структуры останавливает дальнейшие проверки; независимые metadata/field rules собираются вместе в стабильном порядке входных полей и индексов.

Существующие trim/default rules сохраняются. Для character limits используется текущая семантика Java/JS UTF-16 length, а byte limits проверяются в UTF-8; это не расширяет уже действующий skill-description cap. Добавить Unicode boundary tests, чтобы schema/сервис/UI не расходились. JSON Schema остаётся проверкой структуры и получает полный diagnostic projection; окончательный application boundary check применяется даже если JSON Schema пропустила строку.

U+0000 проверяется в известных сохраняемых String полях, включая текстовые конфигурации, до persistence/secret writes. Не вводится общий запрет произвольных Unicode/control characters без действующего бизнес-основания. Секретные поля проверяются без отражения их значений.

Null elements/values проверяются до mapper dereference и `List.copyOf`/`Map.copyOf`, с сохранением существующих defaults для отсутствующей optional collection. Cursor парсер явно обрабатывает timestamp и UUID failures. API key create/update применяют одну проверку allowed project IDs; проверка project-team reference выполняется после проверки прав actor, чтобы не раскрывать чужие ресурсы.

Альтернативы: только `@Column(length=...)`, только frontend `maxLength`, общий catch NPE. Отклонены: первая опция не валидирует, вторая обходится API/import, третья скрывает программные ошибки и не сообщает индекс/поле.

### 3. Audit matrix and acceptance boundaries

Пути backend ниже относительно `backend/src/main/java/ru/hgd/sdlc/`. Каждый ID покрывается задачами и regression fixtures; для каждого length проверяются limit/limit+1, допустимый null/blank, применимая нормализация и отсутствие mutation на отказе.

| ID | Область и источник | Acceptance boundary / исправление |
|---|---|---|
| V01 | `application/catalog/workflow/FlowService.java`, FlowYamlParser/FlowValidator | description 1024, title/flow_id/start_node_id 255, coding_agent 64, risk_level 32; понятный 400 вместо DB failure |
| V02 | `application/catalog/skill/SkillService.java`, SkillPackageService/SkillRestMapper | name/skill_id 255, description 1024 уже есть и получает violation, tag code 128, file path 1024; package/frontmatter/file-size failures |
| V03 | `application/catalog/subagent/SubagentService.java` | name/subagent_id 255, description 512, tag code 128; required/format/state rules |
| V04 | Все catalog services | canonical name 255 после suffix; team_code/source_ref/forked_by 128, source_path 512, forked_from 255; не менять publication/version semantics |
| V05 | `application/project/ProjectService.java` | name 255, description 2000, repo_url 512, default_branch 255; alias validator/default main сохраняются; несуществующий team при admin update отклоняется до FK |
| V06 | `application/team/TeamService.java`, `application/auth/UserAccountPolicy.java`, UserManagementService | team name 255, user display_name 255 в create/update; текущие username/password/role rules получают безопасную диагностику |
| V07 | `application/settings/ScmProviderConfigService.java`, `application/auth/ApiKeyService.java` | SCM name/username 255, URL 1024; API key name 255; null/invalid UUID в allowed_project_ids проверяется в create/update |
| V08 | `application/webhook/service/HookManagementService.java`, `application/externalgate/service/ExternalAdapterConfigService.java` | webhook name/header 128, display_name 255, URL/token 2048; adapter display/active name 160, не ложный duplicate |
| V09 | `application/settings/mcp/McpSettingsValidator.java`, McpSettingsService | canonical name 255, итоговый SECRET binding_key 512 (env/header prefix включён); остальные config errors сохраняют путь |
| V10 | `application/execution/support/CreateRunValidator.java`, RunLifecycleService/RunScheduleService | branch/work/override 255 и Git ref rules до side effects, schedule cron 128/flow alias 64; не ограничивать валидные timezone IDs искусственно |
| V11 | `application/idempotency/IdempotencyService.java`, REST interceptor | header key 128 до reservation; missing header / request body size; exact replay успешных запросов не меняется |
| V12 | REST mappers и project/run/schedule command constructors | files/repositories/outbound_hooks/repository_aliases с null; mapping/branch overrides с null values; run external bindings с null; JSON pointer на элемент |
| V13 | `domain/shared/util/InstantUuidCursor.java`, GlobalExceptionHandler | invalid date при valid UUID; JSON/query/header type/format/required; отсутствующие query parameters, 405/415/413 |
| V14 | FlowValidator, ExternalGateBindingService, ArtifactMaterializer, AuditTxService | node IDs 255/external gate IDs 160; известные логические пути 2048; фактически вычисленные runtime path 2048/key 255 до записи; старые flow проверяются при новом запуске |
| V15 | `application/settings/CatalogValidationService.java`, CatalogUpsertService/CatalogService | те же limits на сохраняемой metadata, не только frontmatter; invalid approved_at/published_at имеют field path; report не содержит SQL |
| V16 | Публичные validators каталога, settings, project templates, run/gate, benchmark, auth/team/webhooks | не терять существующие required/enum/frontmatter/graph/reference/state/size rules; legacy safe fallback для ещё не кодированной причины; не менять допустимость ролей |
| V17 | Общие storage-text checks | U+0000 внутри сохраняемых строк отклоняется до БД без раскрытия значения; binary uploads не объявляются текстом |
| P01 | Catalog/project/team/MCP @Version и известные unique constraints | конкурентный update -> 409; concurrent first-create -> известный duplicate conflict; tags get-or-create не даёт необъяснимый 500 |
| P02 | ExternalAdapterConfigService и остальные broad integrity catches | классифицировать по реальному известному constraint, не всему классу exception; неизвестный DB fault остаётся 5xx |
| F01 | `frontend/src/shared/api/request.ts` | JSON/blob/HTTP stream failures: code/status/details/violations, one body read, legacy `.message`/401 |
| F02 | `frontend/src/shared/lib/errorMessages.ts`, `shared/ui/notifications.ts` | один и много errors локализуются одинаково; safe unknown fallback; field errors; >10/>100 полная доступная сводка |
| F03 | Catalog/flow editors и resource forms | field binding, draft/revision ownership, no stale errors/silent conflict retry; delete/withdraw и metadata не теряют reason |
| F04 | `frontend/src/domains/assistant/hooks/useAssistantThreads.ts` | rename error показывает лимит/причину, draft title остаётся доступен |
| O01 | RunScheduleService и schedule frontend | явный trigger outcome, persisted safe last diagnostics, no false success; очистка после удачной попытки |
| O02 | CatalogService и settings repair UI | safe structured per-file errors, partial status/counters, все возвращённые ошибки доступны |
| O03 | BenchTaskService и tasks-dir UI | invalid YAML/reference/attachments/limits не пропадают молча; opt-in report при сохранении каталога, legacy PUT 204 |

V14 требует двух уровней: сохранение проверяет известные logical paths, а launch/runtime preflight — фактический разрешённый путь с workspace/run/attempt prefix. Runtime-generated glob matches не объявляются заранее известными при save; boundary guard на месте записи возвращает безопасный доменный отказ, а не DB exception. Существующее вычисление key переиспользуется, а не заменяется усечением/хешированием без необходимости.

### 4. Safe classification at real transaction boundaries

REST exception mapping проецирует application violations и Spring binding/type failures в один envelope. Отдельные handlers охватывают missing query, method/media type и payload limits, сохраняя штатные headers вроде `Allow`. Для decoder errors использовать path/ожидаемый тип и безопасные координаты parser, а не raw exception message, source snippets или rejectedValue.

Optimistic locking и известные unique/FK constraints классифицируются по typed cause и allowlist актуальных constraints/SQLState; не по произвольному substring SQL. Безопасная классификация не требует SELECT внутри уже сломанной транзакции. Mutation откатывается, а код/поле назначаются на boundary после rollback. Tag creation делается race-safe get-or-create; если race нельзя безопасно разрешить, возвращается 409. Существующие точечные handlers launch-profile/gate/API специальных кодов сохраняются и используют общую проекцию.

Альтернатива «любое DataIntegrityViolationException = duplicate/400» отвергнута: текущий adapter bug показывает, что это неверно и может скрыть server defects. Текущий общий IllegalArgument handler не используется как универсальная замена application checks; непредвиденные programming errors остаются 5xx.

### 5. One transport decoder and one presentation pipeline

Расширить `ApiRequestError` полями safe server message, raw compatible details и нормализованными violations. Один error-body reader используется JSON/blob/stream HTTP path: прочитать body один раз, попытаться разобрать envelope и legacy field map, затем применить safe status fallback. Сохранить `.message` в формате `code: message` для старых consumers; presentation использует отдельные поля. Non-envelope/proxy HTML не показывать как HTML/JSON; network errors переводить, abort не выдавать за server failure.

Один formatter принимает structured/legacy errors и locale. Приоритет: валидные violations -> legacy field map/errors -> безопасное message -> status/transport fallback. Не объединять projections одного нарушения в дубли. ru/en переводы выбираются по rule code + field label + params, legacy regex остаются fallback для старых ответов, не новым контрактом. Unknown path/rule не исчезают; 5xx не показывают raw payload.

Добавить общий error-summary UI и Ant Design field adapter, не новую form engine. Каждый submit связывает результат с actor/resource/version/revision и снимком отправленных полей; ошибки назначаются только совпадающему контексту. Для catalog/flow сделать metadata/YAML/file path mapping; для project repositories — индекс строки; остальные forms используют wire-name mapping. Нельзя назначить ошибку старого row index после перестановки строк: ownership проверяется по submitted snapshot. Исправление поля удаляет только его stale server errors. Summary постоянна до исправления/повтора/явного dismiss, toast — лишь короткий вход в неё.

Все полученные diagnostics доступны полностью (expand/scroll, без `slice(0,10)`/необратимого `slice(0,100)`). На сервере collector ограничен 200 нарушениями на ответ; при достижении предела добавляет `violations_truncated=true` и UI объясняет необходимость исправить показанное и повторить проверку. Это защита от больших документов, а не молчаливое обещание полного поиска. Сами безопасные message генерируются компактно; длинный пользовательский ввод не подставляется в message.

### 6. Explicit operation results without breaking successful shapes

**Schedule:** trigger возвращает прежние schedule fields плюс `trigger_result: {status: created|failed, run_id?, error?}`. HTTP 2xx обозначает доставленный operation result, не подтверждение launch; новый UI проверяет `trigger_result`. `created` означает committed run, не завершение Git/agent исполнения. Не использовать старый last_run_id как результат новой неудачной попытки. Background/manual last diagnostics сохраняются в новом nullable TEXT `run_schedules.last_launch_error_json` (только безопасный error projection); старый `last_launch_error_code` остаётся. На success оба очищаются.

Отделить outcome создания от записи schedule diagnostics: не сохранять diagnostics в transaction, уже rollback-only из-за вложенного createRun. Использовать существующие transaction-service boundaries с отдельной фиксацией диагностического результата. При конфликте фиксации не повторять createRun и не сообщать ложный success; логировать исходный failure и diagnostics failure раздельно. Overlap и after-commit dispatch не перепроектируются.

**Repair:** сохранить `RepairError.path/message`, добавить code/violations; путь относителен mirror root, raw ex.getMessage не является client-safe API. Непредвиденный DB/IO failure получает общий безопасный code/message и server log. UI позволяет раскрыть весь возвращённый список, не только первые 20.

**Benchmark:** внутренний reindex возвращает `IndexReport {status, scanned, indexed, skipped, errors}` вместо потери причин в `parseTaskDir`. Существующий PUT `/api/benchmark/projects/{id}/tasks-dir` без `include_report` сохраняет 204; с `?include_report=true` возвращает 200 с `benchTasksDir` и `index_report` в штатном envelope. Frontend API wrapper запрашивает report, различает completed/completed_with_errors/failed и показывает per-task diagnostics. Пустой каталог имеет completed с нулевыми counters; непустой каталог с одними invalid tasks — failed report. Top-level invalid/unreadable directory по-прежнему HTTP error. Существующая partial indexing и защита task rows, связанных с historical cells, сохраняются; report не объявляет retained stale index row вновь валидным. Дополнительная persistence benchmark reports не требуется: отчёт доступен caller операции.

Альтернатива throw после caught schedule failure отклонена: можно потерять диагностический update на rollback. Замена benchmark tasks list на объект с diagnostics отклонена из-за несовместимости list consumers.

### 7. Verification and evidence

- Parameterized JUnit tests на V01–V17: границы, Unicode/UTF-8, null elements, derived values, U+0000, safe params, no writes/secret/workspace side effects. Для import дополнительно fixture с коротким frontmatter и длинной metadata.
- MockMvc tests на envelope/legacy projections, malformed body/query/header, 400/404/409/405/415/413, supported headers и genuine 500. На read-only validation проверить отсутствие mutations и неизменные role/default contracts.
- Focused H2 integration tests на transactional rollback и known constraints; opt-in PostgreSQL fixtures на SQLState/constraint classification, varchar/U+0000 и diagnostic-column migration. Использовать существующий opt-in pattern, не добавлять Docker к обычному test.
- Deterministic concurrency tests на optimistic conflict, concurrent create и tag creation; не считать предварительную SELECT-проверку доказательством отсутствия гонки.
- Vitest/Testing Library: JSON/blob/stream HTTP errors/one-read, legacy/new messages, field map, unknown code/path, single/multi ru/en, 12 длинных сообщений, draft/row/revision ownership, rename, schedule false success, repair/index partial outcome.
- При реализации выполнить `./gradlew test`, frontend `npm test`, `npm run typecheck`, `npm run build`; opt-in PG suite отдельно при доступном окружении. Снять UI screenshots для flow/skill field errors, summary и failed schedule trigger. Не выдавать static audit за уже выполненный runtime test.

## Risks / Trade-offs

- [Обширный scope] -> Матрица и отдельные checked tasks по ресурсам; общий контракт первым, consumers/операции последними, без скрытого сужения до description.
- [Legacy клиенты зависят от строк/статусов] -> Новые поля аддитивны, `.message` frontend сохраняется, успехи/специальные коды не меняются; документировать исправленные statuses для невалидных запросов.
- [Parser/DB ошибки раскрывают секрет] -> Отдельный safe projection, allowlist params, тесты с sentinel token/password и запрет SQL snippets.
- [Разные СУБД/семантика длины] -> Application checks до БД, UTF-16/UTF-8 явно закреплены, opt-in PG evidence отдельно от H2.
- [Длинные paths допустимы в YAML, но prefix известен позже] -> Ранняя logical validation плюс runtime guard на реально разрешённом значении; не переписывать сохранённую историю.
- [Ожидаемые unique races маскируют иные SQL failures] -> Allowlist актуальных constraints, отдельный тест неизвестной ошибки остающейся 5xx; не включать удалённые индексы.
- [Partial index выглядит полным успехом] -> Отчёт с counters/errors, opt-in consumer и distinct warning/error UI, защита stale retained task rows.
- [Неатомарные внешние side effects] -> Проверки до reservation/secret/workspace где возможно; failed mutation не оставляет новую version, reservation cleanup сохраняет текущую retry semantics.

## Migration Plan

1. Ввести model/projections и backward-compatible decoders; закрепить старые contract tests до перевода отдельных validation branches.
2. Добавить новый nullable diagnostics column отдельной Liquibase migration и поддержку legacy schedule rows без error JSON. Миграция не меняет лимиты/данные существующих ресурсов.
3. Подключить per-resource validators, parser/protocol/persistence classifiers и импорт; старые receipts не мигрируются и не инвалидируются новыми проверками уже выполненного запроса.
4. Подключить frontend field feedback/summary/локали. Новый frontend работает со старым backend через legacy fallbacks; старый frontend игнорирует новые поля. Для schedule result без trigger_result новый frontend использует существующий last_run_status/last_launch_error_code и показывает неопределённость, а не выдуманный успех.
5. Включить operation reports: schedule outcome + persisted diagnostics, repair item violations и benchmark opt-in report. Legacy PUT benchmark по-прежнему 204.
6. Выполнить regression suites и сохранить результаты/screenshots. На rollback можно откатить приложение без удаления nullable diagnostics column; оставленные данные не мешают старому коду. Схему, receipts и исторические snapshots автоматически не откатывать.
