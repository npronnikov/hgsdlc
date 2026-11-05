# Tasks

## 1. Общий контракт нарушений

- [x] 1.1 Добавить независимую от Spring/Jackson модель violation и совместимые конструкторы ValidationException; проверить unit tests на legacy message/errors и новые code/location/JSON Pointer/params, описать wire contract в `docs/architecture/api-errors.md`.
- [x] 1.2 Реализовать collector и общие storage constraints с UTF-16 character/UTF-8 byte semantics, JSON Pointer escaping, U+0000 и allowlist params; проверить параметризованными тестами limit/limit+1, Unicode, секреты и отсутствие rejectedValue (V17).
- [x] 1.3 Добавить REST projection violations, legacy errors/field details и явного `violations_truncated` при лимите 200; расширить GlobalExceptionHandlerTest/ApiError tests на один/несколько/object-level errors без потери совместимости.

## 2. Parsing и HTTP boundary

- [x] 2.1 Добавить path-aware projection JSON/query/header type/format errors без raw parser source; проверить MockMvc fixtures с UUID/enum/date/number и sentinel secret, включая malformed JSON/YAML (V13).
- [x] 2.2 Обработать missing query, method/media type и payload limits с 400/405/415/413 и штатными headers; проверить реальные endpoint fixtures и genuine unknown exception -> 500, описать status policy в API-документации (V11/V13).
- [x] 2.3 Исправить timestamp/UUID обработку InstantUuidCursor; проверить unit/controller tests на `not-a-date|valid-uuid`, invalid UUID и корректный cursor во всех трёх catalog query endpoints (V13).
- [x] 2.4 Возвращать упорядоченные schema violations с полными путями и явным truncation вместо первой ошибки; проверить несколько ошибок одного объекта/поля и отсутствие зависимых semantic checks при невалидной структуре.

## 3. Flow skill subagent и import boundaries

- [x] 3.1 Подключить flow constraints для metadata/YAML и общих source/fork/canonical fields; проверить FlowServiceTest/FlowControllerTest на V01/V04, derived suffix overflow и неизменность ресурса после 400.
- [x] 3.2 Подключить skill constraints, null file guard, tags/path limits и structured package/frontmatter errors; проверить SkillServiceTest/SkillControllerTest/SkillPackageService tests на V02/V04/V12, включая существующий cap description и `files:[null]`.
- [x] 3.3 Подключить subagent constraints и общие catalog metadata/state rules; проверить create/update/save/publish fixtures с description 512/513, tags и canonical name (V03/V04).
- [x] 3.4 Проверять node ID 255/external gate ID 160 и известные logical artifact paths при read-only validation/save/publish; проверить node field paths, no mutations и сохранение role/default/legacy rejection contracts (V14).
- [x] 3.5 Переиспользовать constraints на фактически записываемой metadata в CatalogValidationService/CatalogUpsertService, включая даты; проверить import fixtures с коротким frontmatter и длинной metadata, invalid approved_at/published_at и отсутствие частичной записи (V15).
- [x] 3.6 Проецировать существующие graph/reference/publication-lock failures в actionable violations без изменения допустимости операций; проверить save/delete/withdraw/reference fixtures и documented catalog limits в API-документации (V16).

## 4. Проекты команды пользователи

- [x] 4.1 Добавить project/repository length checks, guard null repository до immutable copy и проверку team reference при admin update после authorization; проверить ProjectService/controller tests на V05/V12 и сохранение alias/default main behavior.
- [x] 4.2 Добавить team name cap и structured required/version/state failures; проверить TeamService/controller tests на 255/256, blank name, archived-default-team отказ и отсутствие mutation (V06/V16).
- [x] 4.3 Объединить display_name checks create/update пользователя и проекцию текущих password/username/role rules; проверить UserAccountPolicy/UserManagement tests на 255/256, сохранение существующих role rules и отсутствие секретов (V06/V16).
- [x] 4.4 Добавить regression cases U+0000 и nested field pointers для project/team/user input; проверить storage-text guard до repository writes и дополнить API-документацию limits/reference behavior (V17).

## 5. SCM API keys webhooks MCP external adapters

- [x] 5.1 Добавить SCM name/username/URL limits и structured configuration failures; проверить ScmProviderConfigService/controller tests на V07 без изменения существующих provider/URL rules.
- [x] 5.2 Применить общий validator API key name/allowed_project_ids в create/update, включая null/invalid UUID; проверить controller/service tests и сохранение expiry/revocation rules без отражения key material (V07/V12).
- [x] 5.3 Добавить webhook limits и structured format errors; проверить create/update fixtures каждого поля из V08, headers/token redaction и отсутствие mutation.
- [x] 5.4 Добавить MCP canonical-name и итоговый SECRET binding-key limits, path-aware config rules; проверить env/header prefixes, 255/256 и 512/513, отсутствие secret-store writes при отказе и сохранение secret-history behavior (V09/V16).
- [x] 5.5 Проверять external adapter display/active name 160 до secret storage и убрать blanket integrity->duplicate translation; проверить 160/161, реальный duplicate, unknown persistence failure и cleanup/no-orphan behavior (V08/P02).
- [x] 5.6 Добавить redaction/normalization regression fixtures для сохраняемых configuration strings и документировать field/rule/limit mappings SCM/API keys/webhooks/MCP/adapters; проверить отсутствие sentinel secrets во всех error projections (V16/V17).

## 6. Запуски расписания и idempotency input

- [x] 6.1 Валидировать null elements/values перед run/schedule REST mapping и immutable collection copy; проверить каждый список/map из V12, defaults absent collections и отсутствие run/workspace/schedule side effects.
- [x] 6.2 Добавить shared Git branch format/length checks для project repositories/run overrides/work_branch/schedule и schedule cron/flow-alias limits; проверить valid default main, invalid ref, valid overlong cron и no side effects (V10).
- [x] 6.3 Ограничить Idempotency-Key до reservation и сохранить exact replay/cleanup semantics; проверить key 128/129, missing key, повтор успешного запроса и oversized request с 413 (V11).
- [x] 6.4 Добавить validation старого flow при новом запуске и guards реально разрешённых artifact path/key до записи; проверить V14 с runtime prefix/glob outputs и отсутствие изменения historical snapshots.
- [x] 6.5 Подключить safe structured failures существующих run/gate/settings/template/benchmark validators к общему projector; проверить репрезентативные required/enum/env/state/file-size errors и актуализировать API-документацию launch boundaries (V16).

## 7. Persistence conflicts и rollback

- [x] 7.1 Добавить classifier optimistic lock и allowlist актуальных unique/FK constraints на реальных transaction boundaries; проверить known conflicts -> 409, неизвестный DB failure -> 5xx, no raw SQL и отсутствие repository reads из rollback-only transaction (P01/P02).
- [x] 7.2 Закрыть catalog first-create/tag races и management-resource duplicates без broad exception masking; проверить детерминированные concurrent-update/create/tag tests и неизменность проигравшей mutation (P01).
- [x] 7.3 Добавить opt-in PostgreSQL fixtures для SQLState/constraint classification, varchar/U+0000 и race cases по существующему test pattern; проверить, что основной H2 `test` не требует Docker, описать отдельную команду запуска и status policy в test/API docs.

## 8. Общий frontend transport и presentation

- [x] 8.1 Расширить ApiRequestError и общий one-read decoder для JSON/blob/HTTP stream failures; проверить `request.test.ts` на legacy `.message`/401, violations/details/field map, invalid/non-envelope JSON, HTML/plain text, abort/network и blob validation envelope (F01).
- [x] 8.2 Реализовать единый ru/en formatter по rule/path/params с legacy fallback и без дублирования projections; проверить single/multi, unknown rule/path, untranslated safe message и redacted 5xx, описать integration contract в frontend/API docs (F02).
- [x] 8.3 Добавить shared persistent/expandable error summary и Ant Design field adapter; проверить Testing Library fixtures с 12 длинными ошибками, несколькими нарушениями поля, unknown path и явным truncation без необратимой обрезки (F02).
- [x] 8.4 Добавить общий ownership adapter actor/resource/version/revision/submitted rows и очистку только stale field errors; проверить late response, field edit, row reorder, actor/resource switch и отсутствие silent retry (F03).

## 9. Подключение feedback к формам

- [x] 9.1 Подключить field/summary feedback к flow save/publish/read-only validation/delete и skill/subagent save/publish/delete/withdraw; проверить ошибки description/frontmatter/files/references/locks, сохранение YAML/files/draft и stale response fixtures (F03).
- [x] 9.2 Подключить feedback к project creation/settings/repositories/rules/publication templates; проверить nested repository URL path, server validation failures, row ownership и сохранение введённых значений (F03).
- [x] 9.3 Подключить feedback к user/team create/update/password/status actions; проверить локализованные limits/roles/conflicts, открытый dialog и неизменный draft после отказа (F03).
- [x] 9.4 Подключить feedback к SCM/API keys/MCP/runtime settings и project webhooks/external adapters; проверить по каждому domain fixture со structured и legacy error, secret-field feedback без secret values (F03).
- [x] 9.5 Подключить feedback к launch/schedule forms и benchmark wizard/override/export с сохранением специальных recovery codes; проверить field/state/transport errors, model-preflight retry behavior и no false save success (F03).
- [x] 9.6 Сохранить и отобразить server rename failure чата через shared feedback; проверить ограничение title, сохранённый rename draft и неизвестный legacy message (F04).
- [x] 9.7 Обновить frontend usage notes/examples для field/summary/ownership adapters и проверить, что все перечисленные mutation surfaces больше не отбрасывают server reason общим fallback; evidence — component tests из 9.1–9.6 и review списка call sites.

## 10. Достоверный schedule outcome

- [x] 10.1 Добавить nullable `last_launch_error_json` отдельным Liquibase changeset и safe error projection на schedule reads; проверить H2 и opt-in PostgreSQL migration fixtures, legacy rows и rollback совместимость.
- [x] 10.2 Разделить создание run и фиксацию safe diagnostics, добавить trigger_result без удаления schedule fields; проверить RunScheduleService/controller tests на validation/technical failure, old last_run_id, diagnostics conflict и отсутствие повторного createRun (O01).
- [x] 10.3 Сохранять причины фоновых отказов и очищать после успешной попытки без изменения overlap/after-commit dispatch; проверить schedule dispatch/trigger tests и API-документацию result/last diagnostics.
- [x] 10.4 Обновить schedule API types/UI: success только для created outcome, actionable failed outcome и безопасный fallback старого backend; проверить useScheduleList/UI tests, page reload diagnostics и отсутствие старой ошибки после success (O01).

## 11. Repair и benchmark indexing reports

- [x] 11.1 Добавить safe structured per-file errors к repair при сохранении статусов/счётчиков и изоляции элементов; проверить mixed valid/invalid metadata, IO/DB failures, относительные пути и отсутствие SQL/secret values (O02).
- [x] 11.2 Подключить полный expandable repair report к shared feedback; проверить UI на >20 item errors, partial/failure status и отсутствие полного success toast (O02).
- [x] 11.3 Возвращать IndexReport из benchmark reindex/parseTaskDir вместо потери причин; проверить invalid YAML/attachments/reference/limits, mixed/all-invalid/empty directory, counters и сохранность historical referenced task rows (O03).
- [x] 11.4 Добавить opt-in `include_report=true` к tasks-dir PUT с 200 report при сохранении legacy 204; проверить controller/API tests обоих вариантов и top-level unreadable-directory error, документировать новую опцию.
- [x] 11.5 Обновить benchmark frontend API/useTasksDir для запроса report и distinct success/partial/failure feedback; проверить Testing Library fixtures с per-task причинами и сохранение введённого каталога при top-level отказе (O03).

## 12. Сквозная приёмка

- [x] 12.1 Проверить cross-layer regression flow/skill oversized description, null collection, concurrent save, failed schedule trigger и partial repair/indexing; evidence — backend+frontend integration fixtures, покрывающие все V/P/F/O IDs матрицы без подмены runtime evidence статическим аудитом.
  - Evidence (runtime, не статический аудит): oversized description — flow/skill save 4xx с `details.errors`/`violations` (тесты контроллеров 9.x + живой UI-сценарий 12.3); null collection — ViolationCollector/decoder тесты 2.x/9.x; concurrent save — `PersistenceConflictPostgresTest` (4/4, opt-in Postgres) + optimistic-lock тесты сервисов; failed schedule trigger — `RunScheduleService` outcome-тесты O01 + живой сценарий 12.3 (`SCHEDULE_RUN_CREATE_FAILED`); partial repair/indexing — repair report тесты 11.1–11.2 и `IndexReport` тесты 11.3–11.5 (mixed valid/invalid каталоги).
- [x] 12.2 Выполнить полный `./gradlew test` в backend, `npm test`, `npm run typecheck`, `npm run build` во frontend и отдельные opt-in PostgreSQL tests при доступном окружении; записать команды/результаты и явно отметить недоступные проверки.
  - `cd backend && ./gradlew test` — GREEN: 3108 tests, 6 skipped.
  - Opt-in PostgreSQL (docker): `./gradlew postgresMigrationTest` — 3/3; `PersistenceConflictPostgresTest` — 4/4; `InitialAdminBootstrapPostgresConcurrencyTest` — 1/1 (потребовали testcontainers BOM 1.20.6 и `api.version=1.40` для Docker Engine 29).
  - `cd frontend && npx vitest run` — GREEN: 2371 passed, 4 skipped; `npm run typecheck` — чисто; `npm run build` — успешно.
- [x] 12.3 Снять screenshots flow/skill field errors и полной summary, failed schedule trigger и partial report; проверить ru/en, сохранение draft, accessibility/readability и отсутствие secrets, приложить evidence к итоговому отчёту.
  - Screenshot'ы в `evidence/` (ru/en пары): `12-3-flow-save-error-{ru,en}.jpeg` — flow editor, ошибка сохранения с field error («YAML потока › Описание: максимум 1024 символа»), draft сохранён; `12-3-skill-field-error-en.jpeg`, `12-3-skill-save-error-{ru,en}.jpeg` — skill editor, field error + сводная ошибка сохранения; `12-3-schedule-trigger-failure-{ru,en}.jpeg` — «Запустить сейчас» по расписанию с несоздаваемым run: toast «Ошибка / Scheduled run could not be created», красная карточка «СБОЙ ПОСЛЕДНЕГО ЗАПУСКА», метка ошибки в строке.
  - Проверено: ru/en локали, черновики не теряются при ошибке сохранения, в сообщениях нет SQL/secret значений.
  - Partial index report (O03): UI-компонент `TasksDirField` с per-task причинами покрыт тестами 11.5, но не примонтирован ни к одной странице приложения (исторически, и в HEAD тоже) — UI-screenshot снят не был, evidence оставлен на уровне API/тестов (решение пользователя).

## 13. Исправления по повторному review

- [x] 13.1 Фиксировать cron-окно до launch в отдельной транзакции с проверкой исходной версии; проверить отсутствие второго run после сбоя записи diagnostics и отказ проигравшей фиксации до запуска.
- [x] 13.2 Привязать запись исхода к версии исходного snapshot, не затирать конкурентные cron/nextFireAt и не восстанавливать удалённое расписание; проверить реальные transaction boundaries.
- [x] 13.3 Убрать raw parser messages из benchmark YAML parsing/model binding; проверить HTTP index report с sentinel в syntax/type failure.
- [x] 13.4 Инвалидировать pending feedback при edit/clear/смене контекста, перевести async-формы с record на begin/fail; проверить late failure после правки, смены actor/resource и повторного открытия модалки.
- [x] 13.5 Удалять legacy-проекции исправленных violations без возврата их через errors[]; проверить реальные дубли backend, отличающуюся legacy-формулировку и независимую legacy-ошибку.
- [x] 13.6 Разрешить Unicode-ветки при сохранении запрета ASCII controls/DEL; проверить target/work/override branches.
- [x] 13.7 Повторить полные backend/frontend suites, строгий TypeScript, production build и diff check после всех исправлений.
  - `cd backend && ./gradlew test` — 3113 tests, 7 skipped, 0 failures/errors.
  - `cd frontend && npm test -- --maxWorkers=4 --minWorkers=1` — 2372 passed, 4 skipped.
  - `npm run typecheck`, `npm exec tsc -- --noEmit --noUnusedLocals --noUnusedParameters`, `npm run build`, `git diff HEAD --check` — успешно; `openspec validate readable-validation-errors --strict` — valid.
