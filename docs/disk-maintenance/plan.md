# План: авто-очистка воркспейсов ранов (клоны репозиториев) с логом

Baseline: `3493ccff`. Предыдущая итерация (build-dirs cleanup, `5589502d`) откатлена — не возрождать.

## Смысл

Чистим **целиком директории клонированных репозиториев** ранов. `.hgsdlc` **никогда не трогаем**.
Триггеры: ручной (кнопка в Settings) + scheduled-джоба по cron-настройке (`RunWorkspaceCleanupJob`: `TaskScheduler` + `CronTrigger`, пересчёт при `RuntimeSettingsUpdatedEvent`; до 2026-08-18 был фиксированный раз в час). Свободное место меряется по тому тому, где лежит «Корень рабочего пространства» (`DiskSpacePort.of(workspace_root)`, `toRealPath`).
Каждая очистка пишется в **лог** (что / сколько / когда / почему), лог виден в Settings под настройками.

## Семантика

Воркспейс рана: `<workspace_root>/<runId>/` — внутри директории клонов по alias (`main/`, `api/`, legacy `.git` в корне) + `.hgsdlc/` (метаданные платформы: логи, ноды, ACP-маркеры).

**Очистка рана** = удалить все дети `<runRoot>` кроме `.hgsdlc` (если удалять нечего — ран не трогаем и в лог не пишем).

**Last activity** рана = max(`createdAt`, `queuedAt`, `startedAt`, `finishedAt`, max(`audit_events.event_time` рана)).

**Проход 1 — AGE (трешолд времени):** ран чистится, если `now - lastActivity` больше порога:
- терминальные статусы (`RunStatus.isTerminal()`: COMPLETED/FAILED/CANCELLED/CRASHED) → `workspace_retention_days_terminal` (дефолт 3)
- все остальные (активные, вкл. WAITING_GATE/PUBLISH_FAILED) → `workspace_retention_days_active` (дефолт 10)

**Проход 2 — LOW_SPACE (мало места):** если свободное место на volume `workspace_root` < `disk_min_free_gb` — чистим оставшиеся раны по возрастанию lastActivity (старейшие первыми), пропуская раны в статусах RUNNING/QUEUED/WAITING_GATE/HUMAN_TAKEOVER (`resumableInWorkspace` — не рушим живой процесс и не лишаем воркспейс ожидания), пока свободное место не станет ≥ порога или чистить больше нечего.

Reason в логе: `age` | `low_space` (enum `WorkspaceCleanupReason` в domain).

## Настройки (4, key-value `system_settings`, паттерн `acp_idle_timeout_seconds`: default+min+max в `SettingsNormalizer`)

| ключ | дефолт | границы | API-поле |
|---|---|---|---|
| `runtime.disk_min_free_gb` | 10 | 0..1024 (0 = проход LOW_SPACE отключён) | `disk_min_free_gb` |
| `runtime.workspace_retention_days_terminal` | 3 | 1..3650 | `workspace_retention_days_terminal` |
| `runtime.workspace_retention_days_active` | 10 | 1..3650 | `workspace_retention_days_active` |
| `runtime.workspace_cleanup_cron` | `0 0 * * * *` (раз в час) | валидный cron Spring | `workspace_cleanup_cron` |

Пробрасываются через `RuntimeSettingsAssembler` (GET/PUT `/api/settings/runtime`, null = не менять). Геттеры в `SystemSettingStore`: `getDiskMinFreeGb()`, `getWorkspaceRetentionDaysTerminal()`, `getWorkspaceRetentionDaysActive()`, `getWorkspaceCleanupCron()`.

2026-08-18: контракт «null = не менять» доведён до конца — `SettingsController` больше не требует `workspace_root`/`coding_agent`/`ai_timeout_seconds` в каждом PUT (null/absent резолвятся асессемблером из текущих значений; blank по-прежнему 400). До этого частичный PUT только полей очистки падал `workspace_root is required` — UI-Save фичи был сломан на живом бэкенде (моки vitest это прятали).

Харденинг после мультиагентного ревью (22 confirmed): `cleanRun` ловит и `UncheckedIOException` (проход не падает, лог-строки не теряются); запись лога пишется в БД сразу после удаления каждого рана (крэш прохода не теряет записи); AGE-проход тоже перечитывает статус перед удалением и скипает только промоушен в RUNNING (зависшие WAITING_GATE/RUNNING чистим по дизайну retention); при overlap с идущим проходом ручной запуск возвращает `skipped=true` (UI показывает «уже выполняется», а не 0/0); LOW_SPACE чистит только раны под текущим `workspace_root` (место меряем на его томе) и реально исключает AGE-очищенные; guard «имя каталога рана = runId»; retention-настройки читаются один раз за проход; `reschedule()` synchronized + fallback на дефолтный cron при битом значении в БД; событие настроек слушается `AFTER_COMMIT`; пул `TaskScheduler` = 4 (`spring.task.scheduling.pool.size`); `upsert` настройки не перезаписывает `updated_at/by` при неизменном значении; GET-дефолт `assistant_turn_timeout_seconds` = 600 (как в сторе); UI: Save активен только после загрузки настроек, readOnly тянет серверные значения, required-правила на числовые поля, целочисленные `precision={0}`, «Очистить сейчас» не затирает несохранённые правки формы.

## Таблица лога — миграция `094-workspace-cleanup-log.sql`

Регистрируется в `db.changelog-master.yaml` (реальный максимум сейчас 093, CLAUDE.md устарел). H2-совместимо, стиль execution-домена:

```sql
--liquibase formatted sql
--changeset runtime:094-workspace-cleanup-log
CREATE TABLE run_workspace_cleanup_log (
    id UUID NOT NULL PRIMARY KEY,
    cleaned_at TIMESTAMP WITH TIME ZONE NOT NULL,
    run_id UUID NOT NULL,
    run_status VARCHAR(32) NOT NULL,
    size_bytes BIGINT NOT NULL,
    reason VARCHAR(16) NOT NULL,
    triggered_by VARCHAR(128) NOT NULL
);
CREATE INDEX idx_run_workspace_cleanup_log_cleaned_at ON run_workspace_cleanup_log (cleaned_at);
```

- Entity `RunWorkspaceCleanupLogEntity` (domain/execution, Lombok+JPA, id назначает код), порт `RunWorkspaceCleanupLogRepository` (application/execution/port/out: `saveAll`, `findTop100By...CleanedAtDesc`, `deleteByCleanedAtBefore`), JPA-интерфейс + impl `@Bean` в `PersistenceAdaptersConfig`.
- Одна строка на очищенный ран (даже если удалено несколько директорий).
- Подрезка лога старше 90 дней живёт в `RunWorkspaceCleanupService` — покрывает и ручной, и scheduled запуск (идемпотентно).
- Таблицу добавить в `RuntimeIntegrationTestBase.resetRuntimeData()`.

## Backend-компоненты

- **`RunWorkspaceCleanupService`** (application/execution/service, `@Service`): `CleanupWorkspaceResult cleanupWorkspaces(CleanupWorkspacesCommand{triggeredBy})`. Возвращает `CleanupWorkspaceResult(int deletedRunCount, long bytesFreed)`. Внутри: оба прохода, `AtomicBoolean` от реентерабельности (manual + scheduled), время через `ClockPort`, пути через `RunWorkspacePaths.resolveRunWorkspaceRoot(run)` (DB-значение прежде всего), рекурсивное удаление — `WorkspacePort.listDescendantsReverse` + `deleteIfExists` (паттерн `RunCleanupService`), размер — сумма `size` по потомкам. Кандидаты — все раны (порт `ExecutionRunRepository`), lastActivity — одним JPQL `max(event_time) group by runId` по `AuditEventEntity` (constructor expression во вложенный record `ExecutionAuditEventRepository$RunLastActivity`). Ошибка удаления отдельного рана (IOException) — warn-лог и пропуск рана без строки в логе (следующий проход ретраит), не fail-fast.
- **`RunWorkspaceCleanupJob`** (application/execution/service, `@Component`): `TaskScheduler` + `CronTrigger` из настройки `workspace_cleanup_cron` (дефолт/фолбэк `0 0 * * * *` при битом значении в БД); `reschedule()` (`@PostConstruct`, `synchronized`) отменяет предыдущий `ScheduledFuture` при смене cron, переслушивание — `@TransactionalEventListener(AFTER_COMMIT)` на `RuntimeSettingsUpdatedEvent`; try/catch+warn вокруг прохода как `ApiKeyCleanupJob`, triggeredBy=`system`.
- **`DiskSpacePort`** (application/shared/port/out): `DiskSpace(long usableBytes, long totalBytes) for(Path root)`. Impl `DefaultDiskSpaceAdapter` (`Files.getFileStore`) — `@Bean` в `PluginAdaptersConfig` (не `@Component` — чтобы тесты перекрывали `@Primary`-бобом).
- **REST** (RuntimeController, `requirePlatformOperator` первым стейтментом, DTO-рекорды внутри контроллера, snake_case, маппинг в `RuntimeRestMapper`):
  - `GET /api/runtime/workspace-cleanup` → `{log: [{run_id, run_status, size_bytes, reason, cleaned_at, triggered_by}], disk: {free_bytes, total_bytes}}` (лог — последние 100, новые сверху)
  - `POST /api/runtime/workspace-cleanup/run` → `{deleted_run_count, bytes_freed, disk: {free_bytes, total_bytes}}` (triggeredBy = username)
  - Диск отдаётся типом `DiskSpaceInfo(long freeBytes, long totalBytes)` в `application/execution/result`, а не `DiskSpacePort.DiskSpace` напрямую: REST не должен зависеть от `application.shared.port.out` (ArchUnit `RuntimeArchitectureTest`).
- Команда/результат в `application/execution/command|result/`; метод `cleanupWorkspaces` в `ExecutionCommandUseCase` + фасад `RuntimeCommandService`; запрос лога — в `ExecutionQueryUseCase`/`RuntimeQueryService`.

## Frontend (домен `platform/settings`)

Новая секция **над** блоком System Cleanup (в том же пункте меню): компонент `WorkspaceCleanupSection` + хук `useWorkspaceCleanup` + типы/апи. Сверху вниз:

1. строка свободного места («Свободно X из Y»);
2. 4 `SettingRow`: мин. место ГБ / дни для терминальных / дни для остальных (`InputNumber`) + cron автозапуска (`Input`); Сохранить — в хедере через `HeaderActionsPortal` (секция вне родительской `Form` — паттерн webhooks: локальная форма + `PUT /settings/runtime` только с этими полями — фн `updateWorkspaceCleanupSettings`);
3. **лог** — AntD Table (Когда / Ран / Статус / Размер / Причина), размер через `lib/formatBytes.ts`;
4. кнопка «Очистить сейчас» (`POST .../run`, refresh лога и диска), `readOnly` гасит все кнопки.

Блок purge (DatePicker/Preview/Delete) удалён 2026-08-18 как рудиментарный: `SystemCleanupSection`, `useSystemCleanup`, `purgeRuns`, `PurgePreview` и их i18n-ключи снесены (backend `POST /runs/purge` остался). i18n: `settingsPage.*` в en+ru (RU везде, статусы-enum — англ.; для `{{count}}` — русские плюрализмы `_one/_few/_many`). Тест `WorkspaceCleanupSection.test.tsx` по паттерну `McpServersSection.test.tsx` (EN-литералы байт-в-байт; для Save в тесте создаётся DOM-контейнер `#hg-header-actions-root`).

## Skills / docs

- `assistant/skills/settings.md` — блок про авто-очистку (3 настройки, лог, scheduled, «.hgsdlc не удаляется»); новых файлов-скиллов НЕ добавлять (pin 24 в `PageSkillResolverTest`).
- `run-node-error-codes.md` / `run-status-triage.md` — точки «освободить место» ссылаются на новую очистку (легкая правка).
- Этот файл — актуальный план.

## Тесты

- `RunWorkspaceCleanupServiceTest`: AGE по терминальным (3д) и активным (10д); `.hgsdlc` остаётся; лог-строки с reason/size; LOW_SPACE (фейковый `DiskSpacePort`): старейшие первыми, RUNNING пропускается, 0 ГБ = проход выключен; реентерабельность; подрезка лога 90д.
- `RuntimeControllerTest`: GET лог (200 operator / 403 team / 401), POST запуск, PUT настроек с невалидными значениями → 400.
- `SettingsServiceTest`: дефолты+границы+roundtrip 3 ключей.
- Вынужденные правки вне скоупа фичи: `RuntimeSettings` получил 3 новые компоненты (после `assistantTurnTimeoutSeconds`), поэтому позиционные конструкторы в `AssistantPageContextServiceTest`, `SettingsRestMapperTest`, `PublicationServiceTest` дополнены дефолтами 10/3/10 — иначе модуль не компилируется.
- Frontend: `WorkspaceCleanupSection.test.tsx` + `npm run typecheck`.

## Явно НЕ делаем

- Не трогаем `RunCleanupService`/`POST /runs/purge` (это другое: сносит строки БД и `.hgsdlc`).
- Не чистим ассистентские tmp-воркспейсы (не под `workspace_root`).
- Нет dry-run у ручного запуска (кнопка идемпотентна по смыслу: чистит только по правилам).
- Индикатор диска только в Settings (Overview не трогаем).
