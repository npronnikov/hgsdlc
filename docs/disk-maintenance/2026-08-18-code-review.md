# Code review: d7af2e01 — workspace cleanup with retention settings and cleanup log

Дата: 2026-08-18 · ветка `feature/disk-maintenance` · коммит — HEAD.

Метод: воркфлоу сабагентов (39 агентов, 514 tool calls, ~1.3M токенов): 3 тест-агента + 8 ревью-линз параллельно (корректность удаления, настройки, миграция, архитектура, REST, репозитории, тесты/доки, фронтенд) + по 2 независимых верификатора на каждый наход (факты о коде / реальность влияния). Наход считался подтверждённым только при согласии обоих верификаторов.

Итог: **14 находок, 8 подтверждено, 6 plausible (спорный impact либо верификатор умер на 429), 0 опровержено. P0 нет.**

Тесты на коммите: всё зелёное.
- Backend: RunWorkspaceCleanupServiceTest 7/7, SettingsServiceTest 13/13, RuntimeControllerTest 44/44, SettingsControllerTest 16/16, RuntimeRestMapperTest 8/8, SettingsRestMapperTest 2/2 — 90 тестов.
- ArchUnit: ArchitectureTest 7/7, RuntimeArchitectureTest 9/9 (+ PublicationServiceTest 13, AssistantPageContextServiceTest 14, RuntimeCommandServiceLoggingTest 2).
- Frontend: `tsc --noEmit` чисто, vitest settings-домена 17/17, eslint без нарушений.

---

## 🔴 P1/P2 — гонка в AGE-проходе

**`backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunWorkspaceCleanupService.java:152`** — race-condition · CONFIRMED (impact спорный: P1 vs P2)

`cleanByAge` удаляет воркспейсы по устаревшему снапшоту `findAllCleanupCandidates()` (запрос без фильтра статусов) без перечитывания статуса. При этом `cleanForLowSpace` в этом же коммите защищается от ровно этой же гонки (`:187`): комментарий «статус перечитываем на момент удаления: снапшот мог устареть (QUEUED→RUNNING промоушен, апрув гейта)» + `findStatusById` + skip по `resumableInWorkspace` (RUNNING / QUEUED / WAITING_GATE / HUMAN_TAKEOVER), и это закреплено тестом `lowSpaceRechecksRunStatusBeforeDeletion`.

Сценарий: ран в `WAITING_GATE` простоял > `workspace_retention_days_active` (по умолчанию 10 дней); часовой проход начал удалять чужие деревья (минуты на гигабайты); за это время человек апрувит гейт → ран становится RUNNING, агент работает в `main/` — AGE-проход доходит до него по снапшоту и удаляет клон под работающим агентом.

Оценка верификаторов раскололась: первый — P1 (удаление под выполняющимся агентом); второй — P2 (план line 21 и так допускает зачистку простаивающих активных ранов, `.hgsdlc` не трогается, окно узкое). Но асимметрия с LOW_SPACE выглядит как явный недосмотр, а не дизайн.

**Фикс (3 строки):** тот же `findStatusById`-гард перед `cleanRun` для кандидатов с нетерминальным снапшот-статусом + тест.

## 🟠 Подтверждённые P2

### 1. Крэх в середине прохода теряет записи лога очистки
**`RunWorkspaceCleanupService.java:86`** — crash-consistency · CONFIRMED

Файлы удаляются per-run (`:229`), а лог-строки копятся в памяти и пишутся одним сейвом после прохода (`:86`, `:97`). Крэх/OOM/redeploy в середине → уже удалённые воркспейсы навсегда без записей в `run_workspace_cleanup_log`: повторный проход их не восстановит (`cleanRun:223` ранний return без записи при пустом остатке). Противоречит плану («Каждая очистка пишется в лог», «лог-строки не теряются»).

**Фикс:** сохранять запись (или маленький батч) сразу после удаления каждого рана.

### 2. Недетерминированный порядок и TOP-100 в логе
**`backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunWorkspaceCleanupLogJpaRepository.java:11`** — query-correctness · CONFIRMED

`findTop100ByOrderByCleanedAtDesc()` — сортировка только по `cleaned_at` без tiebreaker, но все строки одного прохода получают один и тот же `now` (`:81` → `:233`), id — случайный UUID. Если проход удалил >100 ранов, какие 100 показать и в каком порядке — решает БД; порядок «прыгает» между обновлениями.

**Фикс:** пер-ранный `cleanedAt` (брать `clockPort.now()` внутри `cleanRun`) и/или `findTop100ByOrderByCleanedAtDescIdDesc`.

### 3. InputNumber принимает дробные дни/ГБ
**`frontend/src/domains/platform/settings/ui/WorkspaceCleanupSection.tsx:128,146,158`** — correctness · CONFIRMED

Все три числовых поля без `precision={0}`/`step={1}`. Введённое 2.5 уходит на PUT как есть; Jackson `ACCEPT_FLOAT_AS_INT` молча обрежет до 2 (`SettingsController.java:379`, поля `Integer`), а `saveSettings` игнорирует ответ — форма показывает 2.5, пока в БД 2. Границы min/max совпадают с `SettingsNormalizer` — ок. В flow-editor уже есть прецедент `precision={0}`.

**Фикс:** `precision={0}` на все три InputNumber.

### 4. Deprecated `addonAfter` у InputNumber
**`WorkspaceCleanupSection.tsx:132`** — api-misuse · CONFIRMED

Единственное `addonAfter`-использование в репо; antd 5.29.3 пишет deprecation-warning на каждый рендер (19 раз за тест-сьют). Риск молчаливой потери суффикса «ГБ» в будущем мажоре.

**Фикс:** `Space.Compact` с отдельным аддоном или `suffix`.

## 🟡 Пробелы в тестах

### 5. Гарды конфайнмента удаления не покрыты
**`backend/src/test/java/ru/hgd/sdlc/runtime/application/service/RunWorkspaceCleanupServiceTest.java`** — test-coverage · CONFIRMED

Проверка «последний сегмент = runId» в `cleanRun:208` и `startsWith(workspaceRoot)` в `:180` — единственная защита от рекурсивного удаления произвольной директории в AGE-проходе (`RunWorkspacePaths.resolveRunRoot:34` предпочитает root из БД). Все 7 тестов создают раны только внутри настроенного root с корректным последним сегментом — регресс в гарде не упадёт ни одним тестом. Реалистичный сценарий: смена настройки workspace_root оставляет старые раны указывающими вне текущего root.

**Фикс:** тест с раном, чей workspaceRoot вне root / с чужим последним сегментом: контент жертвы уцелел, записи в логе нет.

### 6. `RunWorkspaceCleanupJob` без тестов
**`backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunWorkspaceCleanupJob.java`** — test-coverage · PLAUSIBLE (impact-верификатор подтвердил, facts умер на 429)

Ноль упоминаний в `backend/src/test`. Непинированы: reschedule при смене cron (`synchronized` + cancel(false) + no-op при равенстве), FALLBACK_CRON при битом значении из БД, `@TransactionalEventListener(AFTER_COMMIT)`. Скилл `settings.md` обещает «применяется сразу после Save» — именно это поведение и не закреплено. (Частично покрывается инцидентально в `SettingsControllerTest` — без ассертов.)

**Фикс:** маленький юнит-тест с замоканным `TaskScheduler`.

### 7. Изоляция падений удаления не протестирована
**`RunWorkspaceCleanupServiceTest.java:219`** — test-coverage · PLAUSIBLE (facts подтверждён, impact умер на 429)

`catch (IOException | UncheckedIOException)` в `cleanRun:240` («не fail-fast», план line 40) — ни один тест не стабает бросающий `WorkspacePort`, хотя инфраструктура (ручное конструирование с Mockito) уже есть.

**Фикс:** тест: один ран кидает IOException → второй всё равно вычищен, его запись в логе есть, у падения записи нет.

## 🟢 Документация / гигиена

### 8. plan.md документирует superseded-дизайн джобы
**`docs/disk-maintenance/plan.md:69`** — docs-consistency · CONFIRMED

Строка описывает `@Scheduled(fixedDelayString = "${runtime.workspace-cleanup-interval-ms:3600000}"...)` — в коде CronTrigger/`reschedule()` (`RunWorkspaceCleanupJob.java:54`), свойств `workspace-cleanup-interval-ms`/`initial-delay-ms` не существует нигде. Сам план в строках 8/34/40 уже описывает новое. Читатель попробует тюнить мёртвое свойство.

**Фикс:** переписать пункт под CronTrigger-дизайн.

### 9. settings.md занижает skip-сет LOW_SPACE
**`backend/src/main/resources/assistant/skills/settings.md:42`** — skill-accuracy · PLAUSIBLE (impact подтверждён, facts умер на 429)

Написано «RUNNING пропускается», фактически `resumableInWorkspace` = RUNNING, QUEUED, WAITING_GATE, HUMAN_TAKEOVER (`RunWorkspaceCleanupService.java:188-198`). Скилл — источник правды ассистента для этого экрана; вопрос «почему не освободился WAITING_GATE-ран» останется без ответа.

**Фикс:** перечислить все четыре статуса.

### 10. Сирота-фикстура e2e
**`e2e/fixtures/flows/stderr-smoke.yaml`** — fixture-consistency · CONFIRMED

Единственное изменение в `e2e/` этого коммита; принадлежит stderr-фиче (3493ccff), не упоминается ни одним спеком (все соседние фикстуры подключены: `ai-stub`, `gate-rework`, `ai-gate-smoke`) и README. Файл описывает «проверку вкладки stderr в Node log» — тема другого коммита; логи показывают ручной smoke в 14:13, через минуты после коммита.

**Фикс:** подключить к спеку + строка в README либо удалить.

---

## Отклонено верификаторами (факты верны, not-a-bug)

- **Автор чейнджсета `runtime:` вместо `hgd:`** (`094-workspace-cleanup-log.sql:2`) — единственное отклонение среди 25 changesets, но явно прописано в plan.md:48; функционально нейтрально (идентичность Liquibase = author+id, конфликтов нет).
- **Мануальный клик во время прохода возвращает 200 с нулями** (`RuntimeController.java:132` ← `cleanupWorkspaces:74` CAS-гард) — задокументированная идемпотентность (plan.md:68 «AtomicBoolean от реентерабельности»), закреплена тестом `skipsWhenCleanupAlreadyRunning`.

## Чистые зоны

Настройки (валидация/нормализация/дефолты/`RuntimeSettingsUpdatedEvent`) — 0 находок. Архитектура — 0 находок, оба ArchUnit-теста зелёные. Миграция 094 корректно зарегистрирована, DDL совпадает с энтити, H2-совместимо. REST-конвенции (record-DTO, локальные `@ExceptionHandler`, роли) соблюдены. Фронтенд: контракт с бэкендом совпадает, i18n-парити ru/en полное, RU-boundary не нарушен, dangling-импортов от удалённого `useSystemCleanup` нет.
