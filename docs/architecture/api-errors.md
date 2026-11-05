# API Error Contract

Единый публичный формат ошибок REST API. Контракт аддитивный: старые consumers
читают прежние поля, новые — структурированные нарушения.

## Envelope

```json
{
  "status": "error",
  "error": {
    "code": "validation_error",
    "message": "description must be at most 1024 characters",
    "details": { }
  },
  "meta": { "timestamp": "..." }
}
```

- `error.code` — публичный код (`validation_error`, `conflict`, `not_found`,
  `forbidden`, `unauthorized`, `internal_error` или специальный код домена).
  Код правила валидации вложен в нарушение и **не** заменяет публичный код.
- `error.message` — первая безопасная причина. Не содержит SQL, stack traces,
  секретов, фрагментов request body и внутренних путей.
- `error.details` — необязателен; см. ниже.

## Структурированные нарушения: `error.details.violations`

Массив объектов, каждый:

| Поле       | Тип      | Описание |
|------------|----------|----------|
| `code`     | string   | Стабильный код правила (см. таблицу). |
| `location` | string   | `body`, `query` или `header` — откуда значение. |
| `path`     | string   | JSON Pointer относительно входа `location` (wire-имена, экранирование `~0`/`~1`). У ошибки операции без поля — пустая строка. Вложенный документ адресуется как `/flow_yaml/nodes/2/id`. |
| `message`  | string   | Безопасное объяснение (то же, что доступно legacy-клиентам). |
| `params`   | object   | Только allowlist-ключи: `max`, `min`, `unit`, `expected_type`, `allowed_values`. Отклонённое значение не передаётся никогда. |

Совместимость: `details.errors` остаётся массивом строк (для ошибок со
списком нарушается зеркало из сообщений нарушений), field-key details Bean
Validation сохраняются. Клиенту не нужно разбирать английский текст, чтобы
распознать правило.

### Коды правил

| Код | Смысл |
|-----|-------|
| `required` | значение отсутствует/пустое |
| `max_length` | UTF-16 длина больше `max` (единицы `unit=characters`) |
| `max_bytes` | UTF-8 длина в байтах больше `max` (`unit=bytes`) |
| `invalid_type` | значение другого типа (UUID/число/boolean/…) |
| `invalid_format` | тип верный, формат нет (дата, cron, ref…) |
| `invalid_value` | значение вне допустимого множества |
| `invalid_path` | недопустимый путь (выход за каталог, абсолютный…) |
| `invalid_text` | текст неприемлем для хранения (например, U+0000) |
| `reference_not_found` | ссылка на несуществующий ресурс |
| `duplicate` | нарушение уникальности |
| `version_conflict` | optimistic-lock / resource_version |
| `state_conflict` | операция недопустима в текущем состоянии |
| `validation_failed` | фолбэк для правил без собственного кода |

### Усечение

Коллекционер ограничен **200** нарушениями на ответ. При достижении предела
в `details` добавляется `violations_truncated: true`; UI обязан объяснить,
что часть диагностик опущена и после исправления показанного проверку нужно
повторить. Молчаливое усечение запрещено.

## Frontend integration contract

Единая цепочка обработки отказа (все транспорты — `apiRequest`,
`apiRequestBlob`, `streamAssistantChat` до начала стрима):

1. **Транспорт** (`src/shared/api/request.ts`): тело HTTP-отказа читается
   ровно один раз (`readApiError`). Штатный конверт → `ApiRequestError`
   c полями `code/status/message/errors/violations/details`; конверт
   распознаётся по структуре, а не по `content-type`. 401 без конверта
   сохраняет контракт `message.startsWith('401')`; legacy `message`
   (`code: message` / `text || statusText`) не меняется. Malformed JSON,
   HTML и plain text не приводят к повторному чтению body.
2. **Форматтер** (`src/shared/lib/errorText.ts`, точка входа `errorTexts`):
   violations → `errors.rules.<code>` (ru/en) с подстановкой allowlist-параметров
   (`max`, `min`, `unit`, `expected_type`, `allowed_values`) и меткой поля из
   JSON Pointer (`errors.fields.*`, строки списков — `errors.rowNumber`);
   неизвестный код → безопасный server `message` с контекстом поля; legacy
   `errors[]`/`message` — существующие `RULES` (`translateLegacyError`),
   неизвестное безопасное сообщение показывается дословно, а не прячется за
   общей фразой; 5xx и HTML/JSON-обломки → `errors.serverError` /
   `errors.transportFallback`. `violations_truncated` отдаётся флагом
   `truncated` и обязан быть показан.
3. **Показ**: toast (`message.errorFrom`) остаётся кратким (срез 10 строк),
   но не является единственным способом прочтения: полный набор строк из
   `errorTexts` показывает сводный компонент `ErrorSummary` (персистентный,
   раскрываемый), а field-адаптеры (`createFieldFeedback` для AntD Form,
   `fieldErrorMap`/`useServerFeedback().fieldErrors` для controlled-инпутов)
   раскладывают body-violations по полям. `useServerFeedback().begin/fail`
   игнорирует отказы предыдущих попыток. Проверку actor/ресурса/ревизии
   выполняет вызывающий редактор, а не field-адаптер.

### Примеры подключения (usage notes)

Общий жизненный цикл мутации (`src/shared/lib/useServerFeedback.ts`):

```tsx
const fb = useServerFeedback();               // summary + поля
const token = fb.begin();                     // новая попытка
try {
  await save(payload);
  if (!fb.isCurrent(token)) return;             // закрытие/правка/новая попытка
  fb.clear();                                  // успех — диагностики нет
} catch (e) {
  fb.fail(token, e);                           // отказ предыдущей попытки игнорируется
}
```

**Сводка (summary adapter)** — `ErrorSummary` показывает все строки
`errorTexts(summaryError)` целиком, с раскрытием и пометкой усечения;
`fallback` — заголовок операции, а не заглушка причины:

```tsx
<ErrorSummary error={fb.summaryError} fallback={t('users.failedSaveUser')} />
```

**Поля AntD Form (field adapter)** — `createFieldFeedback(form)` назначает
`form.setFields` по JSON Pointer'ам. Сводка получает исходную ошибку целиком,
включая диагностики без отрендеренного поля:

```tsx
const fieldFeedback = useMemo(() => createFieldFeedback(form), [form]);
useEffect(() => {
  if (fb.summaryError) fieldFeedback.apply(fb.summaryError);
  else fieldFeedback.clearAll();
}, [fb.summaryError, fieldFeedback]);
// правка поля снимает только его stale-диагностику:
<Form onValuesChange={(ch) => Object.keys(ch).forEach((k) => fb.onFieldEdit(k))}>
```

**Controlled-инпуты (field adapter)** — `fb.fieldErrors` (карта
`fieldErrorMap(summaryError)`) даёт тексты по верхнеуровневым полям формы:

```tsx
<Input status={fb.fieldErrors.title?.length ? 'error' : undefined}
       onChange={(e) => { fb.onFieldEdit('title'); setTitle(e.target.value); }} />
{fb.fieldErrors.title ? <div className="field-error">{fb.fieldErrors.title[0]}</div> : null}
```

**Актуальность ответа** — `begin()`/`fail(token, e)` связывают отказ с последней
попыткой. `onFieldEdit()` инвалидирует pending-ответ предыдущей revision и
снимает только диагностику изменённого поля, включая её legacy-проекцию в
`errors[]`. `clear()` инвалидирует pending-ответы при закрытии/смене контекста.
При смене ресурса/версии/actor вызывающий редактор вызывает `clear()` и
проверяет `isCurrent(token)` до применения успешного ответа. Async
delete/withdraw/rename тоже используют `begin()`/`fail()`; `record()` нужен
только для синхронной установки уже актуальной ошибки.

Правило для всех mutation surfaces: generic-фолбэк (`message.error(t('...'))`
без причины) допустим только как заголовок тоста рядом с персистентной
обратной связью (`fb.record/fail` + `ErrorSummary`); отказ, у которого нет
носителя причины (ни violations, ни legacy `errors`, ни safe message), —
дефект, а не ожидаемое состояние.

Новый код правила добавляется тройкой: константа в `ViolationCodes` (backend)
→ перевод `errors.rules.<code>` в `en.json`/`ru.json` → тест форматтера.
Секретные значения и фрагменты входа в диагностиках отсутствуют с обеих сторон.

## Классификация HTTP-статусов

| Статус | Когда |
|--------|-------|
| 400 | невалидный ввод, отсутствующий обязательный query/header, неразбираемый body |
| 401 / 403 / 404 | без изменений |
| 405 | неподдерживаемый HTTP-метод (сохраняется заголовок `Allow`) |
| 409 | известный конфликт версии/состояния/уникальности (в т.ч. optimistic-lock гонки) |
| 413 | превышен лимит размера запроса |
| 415 | неподдерживаемый Content-Type |
| 422 | `unprocessable_entity` (сохранён существующий смысл) |
| 5xx | непредвиденные технические сбои, безопасное общее сообщение; полная причина — только в серверном логе |

Неклассифицированные нарушения целостности БД **не** переводятся в
дубликаты/validation автоматически: неизвестный сбой остаётся 5xx.

## Read-only flow validation

`POST /api/flows/validate` для невалидного YAML сохраняет HTTP success с
`{valid, errors, normalized_assignments}` в `data` и аддитивно добавляет
`violations`. Малформированный HTTP body — по-прежнему 400.

## Лимиты полей (field → rule → limit)

Проверяются до записи; нарушение возвращается как violation с указанным
`path`. Символьные лимиты — UTF-16, текстовые колонки дополнительно отклоняют
U+0000 (`invalid_text`). Нормализация (trim, регистр) применяется до проверки.

### Каталог (flows / skills / subagents)

| Поле | Лимит | Путь нарушения |
|------|-------|----------------|
| flow node id | 255 | `/flow_yaml/nodes/<i>/id` |
| flow external-gate node id | 160 | `/flow_yaml/nodes/<i>/...` |
| flow artifact path | 2048 | `/flow_yaml/nodes/<i>/...` |
| skill description | 4096 | `/description` |
| skill package file path | 1024 | `/files/<i>/path` |
| subagent description | 512 | `/description` |

### Проекты, команды, пользователи

| Поле | Лимит |
|------|-------|
| project name / repo_url / branch | 255 |
| team name | 255 |
| user display_name | 255 |

### SCM-подключения, API-ключи, webhooks, MCP, внешние адаптеры

| Ресурс | Поле | Лимит | Путь нарушения |
|--------|------|-------|----------------|
| SCM provider | `name`, `username` | 255 | `/name`, `/username` |
| SCM provider | `api_base_url` | 1024 | `/api_base_url` |
| API key | `name` | 255 | `/name` |
| API key | `allowed_project_ids[]` | UUID | `/allowed_project_ids` |
| webhook | `name`, `header_name` | 128 | `/name`, `/header_name` |
| webhook | `display_name` | 255 | `/display_name` |
| webhook | `url`, `token` | 2048 | `/url`, `/token` |
| MCP | `canonical_name` | 255 | `/canonical_name` |
| MCP | SECRET binding key (`env:`/`header:` + имя) | 512 | `/environment/<i>/name`, `/headers/<i>/name` |
| external adapter | `display_name` | 160 | `/displayName` |

Секретные поля (`api_token`, webhook `token`, API key material, MCP secret,
adapter secret) в сообщения не попадают; при отказе записи секреты не
осиротевют (cleanup в том же сценарии). Integrity-конфликт внешнего адаптера
классифицируется только по allowlist известных ограничений
(`uq_external_adapter_name`, PK); неизвестные сбои остаются 5xx.

## Границы запуска (runs / schedules / idempotency)

- `Idempotency-Key` обязателен на идемпотентных эндпоинтах и ограничен **128**
  символами (проверка до reservation; нарушение — `location=header`,
  `path=/Idempotency-Key`). Тело запроса больше **32 MiB** — `413
  payload_too_large`. Повтор успешного запроса с тем же ключом возвращает
  исходный ответ (exact replay).
- null-элемент/значение в `outbound_hooks`, `repository_aliases`,
  `repository_alias_mapping`, `repository_branch_overrides`, `user_files`,
  `external_gate_bindings` — `400` с `required` на JSON Pointer элемента
  (`/repository_aliases/1`, `/repository_branch_overrides/<alias>`), а не NPE.
- Ветки (`target_branch`, `work_branch`, overrides, `default_branch` проекта):
  до **255** символов и правила `git check-ref-format` (без пробелов, `..`,
  `~^:?*[\`, `@{`, ведущего/завершающего `/`, `.lock`); `main` по умолчанию
  валидна; Unicode в именах веток разрешён (запрещены ASCII control и DEL).
- Расписание: `cron_expr` ≤ **128**, `timezone` ≤ **64**,
  `flow_repository_alias` ≤ **64**, `flow_canonical_name` ≤ **255** — до
  разбора cron и любых side effects.
- Новый запуск перепроверяет исторический flow по применимым runtime boundary
  checks (node ID ≤ 255, external-gate ID ≤ 160, логические пути артефактов
  ≤ 2048): вышедший за границы flow отклоняется `400 validation_error` со
  структурированными нарушениями (`/flow_yaml/nodes/<i>/...`) до создания run
  и workspace, история при этом не переписывается.
- Runtime-artifact guards: `artifact_key` ≤ **255** (при переполнении —
  префикс + хеш), разрешённый путь артефакта ≤ **2048**; превышение — доменный
  отказ `PATH_POLICY_VIOLATION` на месте вычисления, а не исключение БД.

## Гонки целостности и опциональные PostgreSQL-проверки

- Потерянная гонка optimistic-lock (`@Version`) — `409 conflict` с нарушением
  `version_conflict`, а не 500.
- Конкурентный first-create (каталог `canonical_name`, MCP `canonical_name`,
  `username`, `uq_project_launch_profile`, `uq_external_adapter_name`) —
  `409 conflict`; классификация идёт по явным именам ограничений или по
  повторному чтению в отдельной транзакции (из rollback-only контекста чтение
  запрещено), но никогда не по широкому catch всего класса исключений.
  Неизвестный DB fault остаётся 5xx.
- Get-or-create тегов выполняется в отдельной транзакции: коллизия PK `tags`
  у конкурента разрешается повторным чтением, а не 500.

### Опциональные PostgreSQL-фикстуры (opt-in)

Основной прогон `cd backend && ./gradlew test` работает на H2
(PostgreSQL-режим) и **Docker не требует**; Postgres-специфичные проверки
помечены `@Testcontainers(disabledWithoutDocker = true)` и без Docker
помечаются **skipped, а не failed** — это status policy: они дополнительная
гарантия паритета с production, а не условие зелёного прогона.

Отдельная команда запуска:

- `cd backend && ./gradlew postgresMigrationTest` — миграция внешних адаптеров;
- `cd backend && ./gradlew test --tests "*PersistenceConflictPostgresTest"` —
  SQLState-классификация (23505/22001/22021), varchar/U+0000 и race-кейсы
  на реальном PostgreSQL (нужен совместимый Docker; при недоступности —
  skipped).

## Безопасность диагностик

Публичные `message`/`params` не содержат: SQL, stack traces, пароли, токены,
содержимое секретных полей, исходный body, абсолютные пути сервера. Ошибка
секретного поля указывает путь без отражения значения.
