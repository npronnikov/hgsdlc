# Project-scoped Outbound Webhooks Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Перенести исходящие вебхуки и их переключатель в настройки каждого проекта, удалить все прежние конфигурации и историю доставок, сохранив работу гейтов.

**Architecture:** Конфигурация хука получает обязательный `project_id`; имена уникальны внутри проекта. Проект хранит собственный флаг `outbound_webhooks_enabled`, по умолчанию `false`. Диспетчер после получения запуска читает флаг и хуки только его проекта; отправка по-прежнему происходит после commit и не влияет на состояние запуска или гейта.

**Tech Stack:** Java 21, Spring Boot, JPA, Liquibase, PostgreSQL/H2, JUnit 5, React, TypeScript, Ant Design, Vitest.

**Execution note:** По запросу пользователя сначала завершить изменения, затем запустить тесты и исправить найденные проблемы.

**Результат реализации:** Код и документация обновлены в ветке `codex/project-outbound-webhooks`. Вместо запланированного `ProjectWebhookSchemaTest` добавлен `ProjectWebhookMigrationTest`, который применяет SQL к схеме со старыми строками и проверяет их очистку. Фактические тесты запускались после реализации: полный `./gradlew test`, `npm run typecheck`, `npm test -- --run` (2245 тестов), `npm run build`, `npm run lint` (0 ошибок), `npm --prefix docs/product test` (10 тестов) прошли. Проверка перехода выполнена на H2; PostgreSQL upgrade smoke остаётся обязательной проверкой перед выпуском. Шаги с ожидаемым предварительным FAIL ниже служат историей плана, а не журналом выполненных команд.

---

## Контракт и границы

- Перенести `GET/PUT /api/webhooks/settings` в `GET/PUT /api/projects/{projectId}/webhooks/settings` с прежним JSON `{ "outbound_enabled": boolean }`.
- Перенести CRUD `/api/webhooks/outbound[/{hookId}]` под `/api/projects/{projectId}/webhooks/outbound[/{hookId}]`; прежние маршруты удалить, не оставлять глобального каталога.
- Оставить историю по маршруту `GET /api/runs/{runId}/outbound-records`, но проверять право просмотра запуска.
- Чтение настроек и списка доступно имеющим доступ к проекту; запись и удаление — пользователям с `project_settings_edit` в доступном проекте. Чужой `hookId` под URL проекта возвращает `404`.
- В проекте с выключенным флагом не отправлять **никакие исходящие события**, включая `GATE_WAITING` и `EXTERNAL_GATE_WAITING`. Состояние ручных и внешних гейтов, их решения и вызовы адаптеров не менять.
- Имена хуков могут совпадать в разных проектах. Изменения каталога и флага применяются к последующим событиям уже существующих запусков этого проекта.
- Устаревшее поле `outbound_hooks` в запросах запуска и расписаний остаётся читаемым и по-прежнему не влияет на доставку; связанные исторические строки `run_outbound_hook` очистить. Не расширять этот шаг рефакторингом форматов запусков.
- Все старые строки `outbound_hook`, `outbound_hook_record`, `run_outbound_hook` удалить однократной миграцией. Старый системный ключ `webhooks.outbound.enabled` удалить; его значение не переносить. Новые проекты и существующие проекты после миграции начинают с выключенной отправкой.

## Карта файлов

| Ответственность | Файлы |
| --- | --- |
| Схема и очистка | `backend/src/main/resources/db/changelog/121-project-outbound-webhooks.sql`, `backend/src/main/resources/db/changelog/db.changelog-master.yaml` |
| Модель и запросы | `backend/src/main/java/ru/hgd/sdlc/domain/project/Project.java`, `backend/src/main/java/ru/hgd/sdlc/domain/webhook/OutboundHookEntity.java`, `backend/src/main/java/ru/hgd/sdlc/application/webhook/port/out/WebhookRepository.java`, `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/webhook/{OutboundHookJpaRepository,WebhookRepositoryImpl}.java` |
| Правила, отправка и API | `backend/src/main/java/ru/hgd/sdlc/application/webhook/service/{HookManagementService,HookDispatchService}.java`, `backend/src/main/java/ru/hgd/sdlc/application/authz/AuthorizationService.java`, `backend/src/main/java/ru/hgd/sdlc/adapters/rest/webhook/WebhookController.java` |
| Проектный UI | Новые `frontend/src/domains/project/settings/{api/projectWebhooksApi.ts,model/projectWebhooks.ts,hooks/useProjectWebhooks.ts,ui/ProjectWebhooksSection.tsx}`; существующие `api/index.ts`, `hooks/index.ts`, `hooks/useProjectSettings.ts`, `ui/ProjectSettingsPage.tsx` |
| Удаление глобального UI | `frontend/src/domains/platform/settings/{api/settingsApi.ts,api/index.ts,model/types.ts,model/index.ts,hooks/useWebhooks.ts,hooks/index.ts,lib/settingsDefaults.ts,lib/index.ts,ui/WebhooksSettingsSection.tsx,ui/index.ts,ui/SettingsPage.tsx}` |
| Переводы и документы | `frontend/src/shared/i18n/locales/{ru,en}.json`, `docs/spec/webhooks/{spec,design}.md`, `docs/product/product-{ru,en}/capabilities/integrations/webhooks-external-api.md`, `docs/user-guide/reference/api-and-webhooks.md`, `docs/onboarding/developer-onboarding.md` |

### Task 1: Схема проекта и очистка старых данных

**Files:** миграция `121-project-outbound-webhooks.sql`, master changelog, `Project.java`, `OutboundHookEntity.java`; новый test `backend/src/test/java/ru/hgd/sdlc/runtime/ProjectWebhookMigrationTest.java`.

- [ ] **Step 1: Зафиксировать падающий интеграционный тест схемы.** На тестовой БД проверить `projects.outbound_webhooks_enabled = false` у существующего проекта, наличие `outbound_hook.project_id` и возможность сохранить одинаковое имя в двух проектах.
- [ ] **Step 2: Запустить тест.** `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ProjectWebhookSchemaTest"`; ожидается FAIL до изменения схемы.
- [ ] **Step 3: Добавить миграцию.** Зарегистрировать файл после `120` в `db.changelog-master.yaml`. В одном changeset: удалить `outbound_hook_record` и `run_outbound_hook`, затем `outbound_hook`; удалить системный ключ; добавить `projects.outbound_webhooks_enabled BOOLEAN NOT NULL DEFAULT FALSE`; создать заново таблицы хуков и истории с прежними полями, FK и индексами. В `outbound_hook` добавить `project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE`, `UNIQUE (project_id, name)`, прежнюю проверку HTTP метода. Таблицу `run_outbound_hook` создать пустой для существующего read path. Для `outbound_hook_record` сохранить FK на хук с `ON DELETE CASCADE`, чтобы удаление конкретного нового хука также удаляло его историю.

```sql
--liquibase formatted sql
--changeset project:121-project-outbound-webhooks
DROP TABLE outbound_hook_record;
DROP TABLE run_outbound_hook;
DROP TABLE outbound_hook;
DELETE FROM system_settings WHERE setting_key = 'webhooks.outbound.enabled';
ALTER TABLE projects ADD COLUMN outbound_webhooks_enabled BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE outbound_hook (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name VARCHAR(128) NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    url VARCHAR(2048) NOT NULL,
    method VARCHAR(16) NOT NULL,
    event VARCHAR(64) NOT NULL,
    header_name VARCHAR(128) NOT NULL DEFAULT 'Authorization',
    token VARCHAR(2048),
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT uq_outbound_hook_project_name UNIQUE (project_id, name),
    CONSTRAINT chk_outbound_hook_method CHECK (method IN ('POST', 'GET', 'PUT'))
);
CREATE INDEX idx_outbound_hook_project_event ON outbound_hook(project_id, event);

CREATE TABLE run_outbound_hook (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    hook_id UUID NOT NULL,
    CONSTRAINT fk_run_outbound_hook_run FOREIGN KEY (run_id) REFERENCES runs(id) ON DELETE CASCADE,
    CONSTRAINT fk_run_outbound_hook_hook FOREIGN KEY (hook_id) REFERENCES outbound_hook(id) ON DELETE CASCADE
);
CREATE INDEX idx_run_outbound_hook_run ON run_outbound_hook(run_id);
CREATE INDEX idx_run_outbound_hook_hook ON run_outbound_hook(hook_id);

CREATE TABLE outbound_hook_record (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    hook_id UUID NOT NULL,
    event VARCHAR(64) NOT NULL,
    payload_json TEXT NOT NULL,
    http_status INT,
    error TEXT,
    fired_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_outbound_hook_record_run FOREIGN KEY (run_id) REFERENCES runs(id) ON DELETE CASCADE,
    CONSTRAINT fk_outbound_hook_record_hook FOREIGN KEY (hook_id) REFERENCES outbound_hook(id) ON DELETE CASCADE
);
CREATE INDEX idx_outbound_hook_record_run_fired ON outbound_hook_record(run_id, fired_at DESC);
```

- [ ] **Step 4: Синхронизировать JPA.** В `Project` добавить `@Builder.Default` boolean `outboundWebhooksEnabled = false` с `@Column(name = "outbound_webhooks_enabled", nullable = false)`; в `OutboundHookEntity` добавить `UUID projectId` и заменить глобальную уникальность `name` на `@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"project_id", "name"}))`.
- [ ] **Step 5: Запустить целевой тест и `compileJava`.** Ожидается PASS и отсутствие Hibernate schema validation error на H2. Полный старый `WebhookControllerTest` до Task 3 ожидаемо несовместим с новой обязательной привязкой к проекту. Повторно проверить PostgreSQL синтаксис миграции в доступном окружении перед выпуском.

### Task 2: Выбор и управление хуками по проекту

**Files:** `WebhookRepository.java`, `OutboundHookJpaRepository.java`, `WebhookRepositoryImpl.java`, `HookManagementService.java`, `HookDispatchService.java`; test `backend/src/test/java/ru/hgd/sdlc/application/webhook/service/HookDispatchServiceTest.java`.

- [ ] **Step 1: Написать падающие тесты.** Два проекта с одинаковыми именами и одним событием: отправка для A не вызывает хук B; выключение A не блокирует B; повторное включение A применимо к следующему событию того же запуска; для `GATE_WAITING` выключение исключает только HTTP вызов.
- [ ] **Step 2: Запустить тест.** `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.webhook.service.HookDispatchServiceTest"`; ожидается FAIL на проектной выборке.
- [ ] **Step 3: Заменить глобальные методы портов запросами с `projectId`.** Реализовать индексируемый запрос Spring Data и проверку имени внутри проекта:

```java
List<OutboundHookEntity> findByProjectIdAndEvent(UUID projectId, WebhookEvent event);
List<OutboundHookEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);
Optional<OutboundHookEntity> findByProjectIdAndName(UUID projectId, String name);
```

- [ ] **Step 4: Обновить `HookManagementService`.** В `list/create/get/update/delete` принимать `projectId`; для операций по ID проверять совпадение `entity.projectId`. Переключатель читать и менять через `ProjectRepository`; обновление выполнять в транзакции и менять `updatedAt` только при смене значения. Обязательное `outbound_enabled` проверять в API, отсутствие проекта выдаёт `404`.

```java
boolean isOutboundEnabled(UUID projectId);
WebhookSettings settings(UUID projectId);
WebhookSettings updateSettings(UUID projectId, boolean enabled);
List<OutboundHookEntity> listOutbound(UUID projectId);
OutboundHookEntity getOutbound(UUID projectId, UUID hookId);
```

- [ ] **Step 5: Обновить `HookDispatchService.dispatch`.** После загрузки `run` получить `run.getProjectId()`, проверить флаг этого проекта и вызвать `findByProjectIdAndEvent(projectId, event)`. Не менять `AfterCommitHookDispatcher`, HTTP payload, обработку ошибок и код гейтов.
- [ ] **Step 6: Запустить тесты `HookDispatchServiceTest` и `AfterCommitHookDispatcherTest`.** Ожидается PASS; каждое доставленное событие имеет запись только хука нужного проекта.
- [ ] **Step 7: Проверить `compileJava`.** Backend commit отложить до Task 3, когда новый REST контракт и существующие интеграционные тесты будут согласованы.

### Task 3: Проектный REST API и права

**Files:** `WebhookController.java`, `AuthorizationService.java`; tests `WebhookControllerTest.java`, `RuntimeControllerTest.java`.

- [ ] **Step 1: Написать падающие MockMvc сценарии.** GET/PUT переключателя и CRUD по двум проектам; чужой hook ID под URL проекта даёт `404`; чужая команда не видит проект; `PRODUCT_OWNER` не меняет хуки; закрытые старые маршруты возвращают `404`; `GET /runs/{runId}/outbound-records` требует право просмотра запуска.
- [ ] **Step 2: Запустить тест.** `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.WebhookControllerTest"`; ожидается FAIL на новых маршрутах.
- [ ] **Step 3: Добавить в `AuthorizationService` правило управления вебхуками**, согласованное с `project_settings_edit`: scoped project, запрет `PRODUCT_OWNER`, доступ операторов как в остальных настройках проекта. Чтение проверять через `requireProjectView`; историю — через `requireRunView`.

```java
Project requireProjectWebhookManage(UUID projectId, User actor);
```

- [ ] **Step 4: Перевести методы контроллера на `/api/projects/{projectId}/webhooks`**, добавить `@AuthenticationPrincipal User`, передавать `projectId` в сервис. Для `PUT settings` отвергать `null`/отсутствующий `outbound_enabled` с `400`; не принимать `project_id` из тела. Историю оставить на отдельном `/api/runs/{runId}/outbound-records` методе с проверкой доступа.
- [ ] **Step 5: Обновить старые интеграционные тесты** `WebhookControllerTest` и `RuntimeControllerTest`, которые сейчас создают глобальный хук через `/api/webhooks/outbound`: создавать его через маршрут соответствующего проекта, явно включать переключатель проекта. Проверить API командой `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.WebhookControllerTest" --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"`; ожидается PASS. Провести также сценарий: выключенный проект создаёт и разрешает гейт, но не получает уведомление `GATE_WAITING`; включённый другой проект получает своё уведомление.
- [ ] **Step 6: Commit backend Tasks 1–3.** `feat(webhook): scope outbound notifications to projects`.

### Task 4: Перенести форму в настройки проекта

**Files:** новые файлы в `frontend/src/domains/project/settings/{api,model,hooks,ui}`, соответствующие `index.ts`; `ProjectSettingsPage.tsx`, `useProjectSettings.ts`; удалить прежние webhook-части в `frontend/src/domains/platform/settings`; локали `ru.json`, `en.json`; tests `frontend/src/domains/project/settings/api/projectWebhooksApi.test.ts`, `frontend/src/domains/project/settings/ui/ProjectWebhooksSection.test.tsx`, `ProjectSettingsPage.test.tsx`, `frontend/src/shared/i18n/locales.parity.test.ts`.

- [ ] **Step 1: Написать падающие frontend тесты.** API использует проектный путь для каждого запроса; форма видна в навигации проекта и отсутствует в глобальных настройках; при смене projectId данные прежнего проекта не отображаются; пользователь с `project_settings_edit=false` видит настройки без кнопок изменения.
- [ ] **Step 2: Запустить точечные тесты.** `cd frontend && npm test -- --run src/domains/project/settings/api/projectWebhooksApi.test.ts src/domains/project/settings/ui/ProjectWebhooksSection.test.tsx src/domains/project/settings/ui/ProjectSettingsPage.test.tsx`; ожидается FAIL до переноса.
- [ ] **Step 3: Перенести типы и API** в домен проекта, не импортировать проектный UI из `platform/settings` (границы lint). Сохранить формат формы и прежнее маскирование токена. Примеры сигнатур:

```ts
getProjectWebhookSettings(projectId: string): Promise<ProjectWebhookSettings>;
updateProjectWebhookSettings(projectId: string, payload: ProjectWebhookSettings): Promise<ProjectWebhookSettings>;
listProjectOutboundWebhooks(projectId: string): Promise<ProjectOutboundWebhook[]>;
saveProjectOutboundWebhook(projectId: string, payload: OutboundHookFormValues, id: string | null): Promise<ProjectOutboundWebhook>;
deleteProjectOutboundWebhook(projectId: string, id: string): Promise<void>;
```

- [ ] **Step 4: Перенести hook и UI.** `useProjectWebhooks(projectId)` должен сбрасывать список при смене ID и игнорировать устаревшие ответы старого проекта. `ProjectWebhooksSection` получает `projectId` и `readOnly`; сохранить таблицу, модальное редактирование, подтверждение удаления и сохранение переключателя. Список событий синхронизировать с `WebhookEvent`, включая `EXTERNAL_GATE_WAITING` и `EXTERNAL_GATE_RESOLVED`. Добавить `Webhooks` в `PROJECT_SETTINGS_SECTIONS`; `readOnly` вычислять из `canEditProjectSettings(user)`.
- [ ] **Step 5: Удалить глобальную секцию и её мёртвые экспорты.** Удалить старые `useWebhooks.ts`/`WebhooksSettingsSection.tsx`, функции в `settingsApi.ts`, типы и константы; обновить оба языка так, чтобы подсказка говорила о запусках **этого проекта**. Проверить, что ссылки на `Webhooks Settings` в глобальном Settings не остались.
- [ ] **Step 6: Запустить точечные тесты, `npm run typecheck`, `npm run build` и `npm test -- --run`.** Ожидается PASS, паритет локалей и отсутствие нарушений доменных импортов.
- [ ] **Step 7: Commit.** `ui(webhook): move outbound settings into project`.

### Task 5: Документация и сквозная проверка

**Files:** `docs/spec/webhooks/{spec,design}.md`, `docs/product/product-{ru,en}/capabilities/integrations/webhooks-external-api.md`, `docs/user-guide/reference/api-and-webhooks.md`, `docs/onboarding/developer-onboarding.md`; affected backend/frontend tests.

- [ ] **Step 1: Обновить контракт документации.** Указать проектные маршруты, проектный переключатель, default `false`, выбор по текущему проекту и необратимую очистку старых хуков и истории при применении миграции. Удалить заявления о глобальном каталоге/переключателе и устаревшие инструкции по выбору хука при запуске. В документах, где ещё описаны удалённые входящие вебхуки, убрать эти утверждения при правке раздела.
- [ ] **Step 2: Проверить сквозные сценарии.** На двух проектах создать одинаковые имена и события; включить только один; выполнить события `RUN_COMPLETED` и `GATE_WAITING`; убедиться, что HTTP и записи доставки появляются только у включённого проекта. Выключить переключатель во время существующего запуска и проверить следующее событие. Проверить, что гейт при этом продолжает ожидать/принимать решение либо внешний адаптер выполняется независимо.
- [ ] **Step 3: Проверить очистку на копии БД с прежними строками.** Применить Liquibase `121`; убедиться, что старые конфигурации, `run_outbound_hook` и `outbound_hook_record` пусты, старый системный ключ отсутствует, а проекты получили `false`. Затем создать новые хуки в разных проектах и проверить scoped uniqueness. Если доступна только H2, явно отметить, что PostgreSQL upgrade smoke остаётся обязательным перед выпуском.
- [ ] **Step 4: Полная проверка.** `cd backend && ./gradlew test`; `cd frontend && npm run typecheck && npm test -- --run && npm run build`. Ожидается PASS. Проверить `git diff --check`, поиск старых REST маршрутов и глобального переключателя.
- [ ] **Step 5: Commit.** `docs(webhook): document project scoped notifications`.

## Риски и контроль

| Риск | Контроль |
| --- | --- |
| Ошибка порядка удаления таблиц в Liquibase | Сначала обе зависимые таблицы, затем `outbound_hook`; проверить на H2 и PostgreSQL. |
| Отправка хука соседнего проекта | Запрос `project_id + event` на уровне БД и тест с двумя проектами с одинаковым именем. |
| Доступ к чужой конфигурации по известному UUID | Проверка project scope на каждом GET/PUT/DELETE и тесты `404`/`403`. |
| Переключатель случайно влияет на выполнение гейта | Изменять только `HookDispatchService`; проверить состояние и решение гейта при выключенной отправке. |
| Старая глобальная настройка включает новый проект | Удалить системный ключ, default `false` для всех проектов и проверить в тесте миграции. |
| Старый UI или API продолжает показывать глобальные хуки | Удалить глобальную секцию и маршруты; проверить поиском и тестами. |

## Критерии готовности

- [ ] Каждый проект имеет независимый выключенный по умолчанию переключатель и собственный каталог исходящих хуков.
- [ ] Одинаковые имена разрешены в разных проектах; чужие хуки не видны, не изменяются и не отправляются.
- [ ] После миграции нет старых настроенных хуков, их записей доставки и глобального переключателя.
- [ ] Выключение исходящих вебхуков подавляет только HTTP уведомления, включая события гейтов; сами гейты работают.
- [ ] Новые доставки видны в истории запуска только пользователям с доступом к запуску.
- [ ] Полные backend тесты, frontend тесты, typecheck, build и `git diff --check` проходят.
