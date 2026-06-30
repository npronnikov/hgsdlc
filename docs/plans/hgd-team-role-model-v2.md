# HGD Team-Scoped Role Model (Option 2)

## Goal

Перевести HGD с преимущественно системных ролей и точечных проверок доступа на более явную и устойчивую модель:

- есть **глобальные роли** для системного управления;
- есть **командные роли** для работы внутри своей команды;
- каждый проект принадлежит **ровно одной команде**;
- пользователь состоит **ровно в одной команде** или не состоит ни в одной;
- доступ к проектам, run, gate и UI определяется через централизованную **action matrix**.

Эта модель берёт сильную идею из `mAIster`:

- централизованный authz-слой;
- разделение global scope и project/team scope;
- проверка доступа по действиям, а не только по перечислению ролей в контроллерах.

Но в отличие от `mAIster` она остаётся проще:

- без multi-team membership;
- без project membership table;
- без дополнительных guest/external/team-sharing сценариев.

## Why Change

Сейчас HGD уже имеет рабочую аутентификацию и роли, но авторизация распределена между:

- [Role.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/domain/auth/Role.java)
- [SecurityConfig.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/bootstrap/SecurityConfig.java)
- `@PreAuthorize(...)` в REST-контроллерах, например:
  - [ProjectController.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java)
  - [SettingsController.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java)
  - [UserManagementController.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/adapters/rest/auth/UserManagementController.java)
- ручные проверки в runtime-сервисах, например:
  - [RuntimeQueryService.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java)
  - [GateDecisionPolicyService.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateDecisionPolicyService.java)

Главные ограничения текущего состояния:

1. `PRODUCT_OWNER` и другие бизнес-роли пока не привязаны к команде или проекту.
2. Проверки доступа описаны в разных слоях и не образуют единую матрицу действий.
3. UI уже показывает разные возможности по ролям, но логика частично дублируется на фронтенде, например в [Projects.jsx](/Users/nick/IdeaProjects/human-guided-development/frontend/src/pages/Projects.jsx) и других страницах.
4. Нельзя надёжно выразить правило: "команда работает только со своими проектами".
5. Ограничение "launch source зависит от роли" сейчас архитектурно не закреплено.

## Recommended Model

### Principle

Пользователь относится ровно к одному из двух классов:

1. **Глобальный пользователь**
   - имеет одну глобальную роль;
   - не обязан быть привязан к команде;
   - работает в системном масштабе.
2. **Командный пользователь**
   - имеет одну командную роль;
   - обязан иметь `team_id`;
   - работает только с проектами своей команды.

Рекомендуемое упрощение: **не поддерживать гибридные аккаунты** на первом этапе.

То есть:

- либо `ADMIN`;
- либо `FLOW_CONFIGURATOR`;
- либо `PRODUCT_OWNER` команды X;
- либо `TEAM_MEMBER` команды X.

Это проще для эксплуатации, UI, миграции и поддержки. Если позже понадобится гибридный аккаунт, его можно добавить как отдельную эволюцию модели, а не тащить в первую версию.

## Target Roles

| Role | Scope | Main Purpose | Team Required | Notes |
|---|---|---|---|---|
| `ADMIN` | global | Полный системный доступ | No | Управление пользователями, настройками, каталогом, любыми проектами и run |
| `FLOW_CONFIGURATOR` | global | Управление каталогом и настройками | No | Почти как admin, но без user management |
| `PRODUCT_OWNER` | team | Продуктовая работа в проектах своей команды | Yes | Запуск только из продуктового UI |
| `TEAM_MEMBER` | team | Операционная работа и gate approval в проектах своей команды | Yes | Переименованный `TECH_APPROVER`; запуск через `#/run-console`; каталог только read-only |

## Target Data Model

### New Core Entities

#### `teams`

Минимальный состав:

- `id`
- `key`
- `name`
- `status`
- `created_at`
- `updated_at`
- `resource_version`

#### `projects.team_id`

Каждый проект обязан принадлежать одной команде.

#### `users`

Рекомендуемая целевая форма:

- `global_role` nullable enum: `ADMIN | FLOW_CONFIGURATOR`
- `team_role` nullable enum: `PRODUCT_OWNER | TEAM_MEMBER`
- `team_id` nullable FK to `teams`

### Integrity Rules

| Rule | Meaning |
|---|---|
| `global_role` and `team_role` cannot both be set | Исключаем гибридные аккаунты в V1 |
| `team_role` requires `team_id` | Командная роль всегда привязана к команде |
| `global_role` does not require `team_id` | Системный пользователь работает без команды |
| `projects.team_id` is mandatory | Любой проект имеет owning team |
| `users.team_id` without `team_role` is invalid in V1 | Не храним "пустое членство" |

### Service Principals / API Keys

Эта role model относится только к **human users**:

- интерактивным пользователям UI;
- token-based пользовательским аккаунтам.

`API keys`, webhook callers и другие machine/service principals:

- не входят в модель `global_role/team_role`;
- не участвуют в `team membership`;
- не участвуют в migration mapping текущих human roles;
- используют отдельную authz-ветку.

Если позже понадобится project-scoped machine access, его лучше вводить как отдельную модель service principals, а не смешивать с human roles в V1.

## Authorization Rules

### Decision Order

Доступ должен вычисляться централизованно в одном authz-слое:

1. Если пользователь `ADMIN`:
   - доступ разрешён.
2. Если действие системное и требует `FLOW_CONFIGURATOR`:
   - разрешить только `FLOW_CONFIGURATOR` или `ADMIN`.
3. Если действие командное:
   - определить owning `project_id` и `team_id` для целевой сущности;
   - если запрос идёт по `projectId`, использовать `projects.team_id`;
   - если запрос идёт по `runId`, резолвить `run -> project_id -> team_id`;
   - если запрос идёт по `gateId`, резолвить `gate -> run/project -> team_id`;
   - проверить `user.team_id == team_id`;
   - затем проверить `team_role` на минимально допустимую роль для действия.

### Centralized Authz API

По структуре HGD сюда просится отдельный сервис уровня application, аналогичный идее `mAIster`:

- `requireGlobalRole(...)`
- `requireProjectAction(projectId, action, user)`
- `canViewSettings(user)`
- `canEditSettings(user)`
- `canLaunchFromProductUi(projectId, user)`
- `canLaunchFromRunConsole(projectId, user)`

Нужно уйти от прямого размазывания правил по:

- `@PreAuthorize("hasRole(...)")`
- frontend-условиям
- ad hoc проверкам в runtime и publication сервисах.

### Scope Resolution and Query Filtering

Team isolation должна обеспечиваться не только в контроллерах и application-сервисах, но и в query/repository layer.

Обязательное правило:

- любая filterable project-scoped сущность должна читаться уже в рамках authz scope;
- для team roles запросы к `projects`, `runs`, `gates`, inbox, overview, history, search, counts и aggregates должны включать team predicate;
- доступ по `runId` и `gateId` не должен сначала загружать "чужой" объект и только потом запрещать доступ;
- repository/query методы должны уметь работать в scoped-виде, например:
  - `findProjectByIdAndTeamId(...)`
  - `findRunByIdAndTeamId(...)`
  - `findGateByIdAndTeamId(...)`
  - `listRunsByTeamId(...)`
  - `countGatesByTeamId(...)`

Практический смысл: если объект вне scope команды пользователя, backend должен получать `not found` или пустой результат уже на уровне query/repository layer.

## Role Matrix

### High-Level Capability Table

| Capability | ADMIN | FLOW_CONFIGURATOR | PRODUCT_OWNER | TEAM_MEMBER |
|---|---|---|---|---|
| View users | Yes | No | No | No |
| Manage users | Yes | No | No | No |
| View settings | Yes | Yes | Yes | Yes |
| Edit settings | Yes | Yes | No | No |
| View catalog (`flows/rules/skills`) | Yes | Yes | Yes | Yes |
| Edit catalog drafts | Yes | Yes | No | No |
| Publish catalog versions | Yes | Yes | No | No |
| Create projects | Yes | Yes | Yes, own team only | No |
| Edit/archive projects | Yes | Yes | Yes, own team only | No |
| View projects | Yes | Yes | Yes, own team only | Yes, own team only |
| Launch from product UI | Yes | Yes | Yes, own team only | No |
| Launch from `#/run-console` | Yes | Yes | No | Yes, own team only |
| View team runs | Yes | Yes | Yes, own team only | Yes, own team only |
| Cancel/retry/recover team runs | Yes | Yes | Yes, own team only | Yes, own team only |
| View gate inbox / answer gates | Yes | Yes | Yes, own team only | Yes, own team only |

### Menu Visibility Matrix

Это целевая матрица для frontend navigation. Она описывает, какие основные меню должны быть видимы пользователю. Конкретные route names могут отличаться, но policy должна соответствовать этой таблице.

| Menu / Navigation Entry | ADMIN | FLOW_CONFIGURATOR | PRODUCT_OWNER | TEAM_MEMBER |
|---|---|---|---|---|
| `Overview` | Visible | Visible | Visible | Visible |
| `Projects` | Visible | Visible | Visible, own team scope | Visible, own team scope |
| `Flows` | Visible | Visible | Visible | Visible |
| `Rules` | Visible | Visible | Visible | Visible |
| `Skills` | Visible | Visible | Visible | Visible |
| `Catalog Requests` | Visible | Visible | Hidden | Hidden |
| `Benchmark` | Visible | Visible | Hidden | Hidden |
| `Product Launch / Idea to Dev` | Visible | Visible | Visible | Hidden |
| `Schedule Run` | Visible | Visible | Hidden | Visible, own team scope |
| `Runs / Run Console` | Visible | Visible | Hidden | Visible, own team scope |
| `Gates Inbox` | Visible | Visible | Optional direct menu, but capability visible | Optional direct menu, but capability visible |
| `Settings` | Visible | Visible | Visible, read-only | Visible, read-only |
| `Users` | Visible | Hidden | Hidden | Hidden |

Дополнительные правила:

- `PRODUCT_OWNER` не должен видеть navigation entry, ведущий в `#/run-console`.
- `TEAM_MEMBER` не должен видеть navigation entry, ведущий в product launch path.
- `ADMIN` и `FLOW_CONFIGURATOR` могут видеть оба launch path.
- `Flows`, `Rules`, `Skills` видимы всем, но для team roles это browse/read-only navigation.
- `Catalog Requests` и `Benchmark` относятся к системному/платформенному контуру и в V1 скрыты от team roles.

### Read / Edit Matrix by Section

Эта матрица нужна для UI и backend policy одновременно: какие разделы и функции доступны на чтение, а какие на изменение.

| Section / Function | ADMIN | FLOW_CONFIGURATOR | PRODUCT_OWNER | TEAM_MEMBER |
|---|---|---|---|---|
| Users | Read/Write | No access | No access | No access |
| Settings | Read/Write | Read/Write | Read-only | Read-only |
| Catalog: Flows | Read/Write | Read/Write | Read-only | Read-only |
| Catalog: Rules | Read/Write | Read/Write | Read-only | Read-only |
| Catalog: Skills | Read/Write | Read/Write | Read-only | Read-only |
| Catalog Requests / Publication Queue | Read/Write | Read/Write | No access | No access |
| Projects list/details | Read/Write, all projects | Read/Write, all projects | Read/Write, own team only | Read-only, own team only |
| Change `projects.team_id` | Write, all projects | No access | No access | No access |
| Product launch flow | Read/Write, all projects | Read/Write, all projects | Read/Write, own team only | No access |
| Run Console | Read/Write, all projects | Read/Write, all projects | No access | Read/Write, own team only |
| Runs history/details | Read/Write, all projects | Read/Write, all projects | Read/Write, own team only | Read/Write, own team only |
| Gates inbox / gate response | Read/Write, all projects | Read/Write, all projects | Read/Write, own team only | Read/Write, own team only |
| Schedule Run | Read/Write, all projects | Read/Write, all projects | No access | Read/Write, own team only |
| Benchmark | Read/Write | Read/Write | No access | No access |

Принципы чтения этой таблицы:

- `Read-only` означает: пользователь может открыть список, карточку, детали, историю и связанные readonly screens, но не может создавать, публиковать, архивировать, переназначать или менять конфигурацию.
- `Read/Write` означает: пользователь может выполнять допустимые mutation actions в рамках своего scope.
- `No access` означает: и меню, и route-level access, и backend actions должны быть закрыты.
- Для team roles любой `Read`, `Write` или `Read/Write` всегда ограничен owning team scope.

### Action Matrix

Рекомендуется ввести enum или registry вида `ActionCode -> AccessRule`.

| Action Code | Scope | Allowed Roles |
|---|---|---|
| `users.view` | global | `ADMIN` |
| `users.manage` | global | `ADMIN` |
| `settings.view` | authenticated | all authenticated roles |
| `settings.edit` | global | `ADMIN`, `FLOW_CONFIGURATOR` |
| `catalog.view` | authenticated | all authenticated roles |
| `catalog.edit` | global | `ADMIN`, `FLOW_CONFIGURATOR` |
| `catalog.publish` | global | `ADMIN`, `FLOW_CONFIGURATOR` |
| `projects.create` | global/team | `ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER` |
| `projects.view` | project/team | `ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER`, `TEAM_MEMBER` |
| `projects.edit` | project/team | `ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER` |
| `projects.archive` | project/team | `ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER` |
| `runs.launch.product_ui` | project/team | `ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER` |
| `runs.launch.run_console` | project/team | `ADMIN`, `FLOW_CONFIGURATOR`, `TEAM_MEMBER` |
| `runs.view` | project/team | `ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER`, `TEAM_MEMBER` |
| `runs.operate` | project/team | `ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER`, `TEAM_MEMBER` |
| `gates.view_inbox` | project/team | `ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER`, `TEAM_MEMBER` |
| `gates.respond` | project/team | `ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER`, `TEAM_MEMBER` |

## Important Design Choice: Launch Source Must Be Enforced on the Backend

Требование:

- `PRODUCT_OWNER` запускает только из продуктового интерфейса;
- `TEAM_MEMBER` запускает только из `#/run-console`.

Это нельзя оставлять только на фронтенде. Иначе любой клиент сможет вызвать один и тот же backend endpoint.

Рекомендуемое решение:

1. либо разделить backend endpoints:
   - `POST /api/product/runs`
   - `POST /api/runs`
2. либо добавить обязательный `launch_source` и валидировать его в authz:
   - `PRODUCT_UI`
   - `RUN_CONSOLE`

Рекомендация: **разделить actions даже если endpoint пока останется один**. На уровне домена и authz правило должно уже существовать как разные действия:

- `runs.launch.product_ui`
- `runs.launch.run_console`

Иначе это ограничение быстро растворится в UI-условиях.

## Recommended Behavior by Domain

### Users

- Пользователями управляет только `ADMIN`.
- `FLOW_CONFIGURATOR` не может ни просматривать, ни менять пользователей.
- Это соответствует исходному пожеланию: "как admin, но без управления юзерами".

### Settings

- Все авторизованные пользователи видят настройки на чтение.
- Изменять настройки могут только `ADMIN` и `FLOW_CONFIGURATOR`.
- Значит `SettingsController` должен быть разделён на read-actions и write-actions, а не только на текущие `@PreAuthorize("hasRole('ADMIN')")` в части маршрутов.

### Catalog

Каталог `flows/rules/skills` в V1 рекомендуется оставить **глобальным**.

- `ADMIN` и `FLOW_CONFIGURATOR`:
  - создают;
  - редактируют;
  - публикуют.
- `PRODUCT_OWNER` и `TEAM_MEMBER`:
  - только читают.

Это сознательное ограничение.

Причина:

- в текущем HGD каталог не разделён по командам;
- если дать `TEAM_MEMBER` редактирование без публикации, сразу появится новый сложный домен:
  - draft ownership;
  - видимость draft;
  - коллизии редактирования;
  - продолжение чужих draft;
  - публикация после review.

Для первой версии это лишняя сложность без гарантированной пользы.

### Projects

Проект должен иметь `team_id`.

Рекомендуемая модель управления:

- `ADMIN` и `FLOW_CONFIGURATOR`:
  - создают и меняют любые проекты.
- `PRODUCT_OWNER`:
  - создаёт и меняет проекты только своей команды.
  - не может менять `projects.team_id`.
- `TEAM_MEMBER`:
  - видит проекты своей команды;
  - не создаёт и не архивирует их.

Отдельное правило:

- менять `projects.team_id` может только `ADMIN`;
- перенос проекта между командами считается административной операцией;
- `FLOW_CONFIGURATOR` и `PRODUCT_OWNER` не могут переназначать проект другой команде.

### Runs

- `PRODUCT_OWNER`:
  - запускает run только через продуктовый UI;
  - видит и ведёт run своей команды.
- `TEAM_MEMBER`:
  - запускает run через `#/run-console`;
  - видит и ведёт run своей команды.
- `ADMIN` и `FLOW_CONFIGURATOR`:
  - могут запускать и сопровождать любые run.

### Gates

В первой версии можно не сохранять отдельную роль уровня старого `TECH_APPROVER`.

Рекомендуемое упрощение:

- gate-решения внутри проекта разрешены всем ролям, имеющим право `runs.operate` в рамках своей команды;
- если позже понадобится более тонкая сегментация, её лучше добавлять через отдельные gate policies или node-level restrictions, а не сразу через пятую верхнеуровневую роль.

Практически это означает:

- текущий `TECH_APPROVER` переименовывается в `TEAM_MEMBER`;
- после переименования на него накладываются целевые ограничения новой модели;
- `TEAM_MEMBER` сохраняет семантику gate approver внутри своей команды, но не получает прав на редактирование каталога, изменение настроек или user management.

## Migration from Current Roles

### Current Roles

Текущая модель:

- `ADMIN`
- `FLOW_CONFIGURATOR`
- `PRODUCT_OWNER`
- `TECH_APPROVER`

### Recommended Mapping

| Current Role | New Model |
|---|---|
| `ADMIN` | `global_role = ADMIN` |
| `FLOW_CONFIGURATOR` | `global_role = FLOW_CONFIGURATOR` |
| `PRODUCT_OWNER` | `team_role = PRODUCT_OWNER`, `team_id = required` |
| `TECH_APPROVER` | rename to `TEAM_MEMBER`, assign `team_role = TEAM_MEMBER`, `team_id = required` |

### Transitional Note

Переход лучше делать поэтапно:

1. добавить новую модель данных;
2. начать вычислять authz по новой модели;
3. оставить legacy `Role` и `user_roles` как совместимость на время миграции;
4. после cutover удалить старые ветки логики.

Не рекомендуется пытаться "переключить всё за раз" в одном большом PR.

Отдельно важно:

- сначала переименовать текущую семантику `TECH_APPROVER` в `TEAM_MEMBER`;
- затем уже накладывать ограничения целевой V2-модели на новую роль `TEAM_MEMBER`.

## Implementation Plan

### Phase 1: Introduce Team Domain and New Role Fields

**Goal:** добавить минимальные сущности и поля, не ломая текущий runtime.

Сделать:

1. Добавить `teams` table.
2. Добавить `projects.team_id`.
3. Добавить `users.global_role`, `users.team_role`, `users.team_id`.
4. Заполнить миграцию начальными данными:
   - создать default team;
   - перенести всех текущих пользователей в default team;
   - привязать все текущие проекты к default team;
   - выполнить rename/mapping `TECH_APPROVER -> TEAM_MEMBER`;
   - обновить seed users под новую модель.
5. Оставить current `users.role` и `user_roles` временно как legacy compatibility layer.

### Phase 2: Centralize Authorization

**Goal:** перестать описывать доступ как набор локальных условий.

Сделать:

1. Добавить новый authz service в backend application layer.
2. Ввести перечень action codes.
3. Добавить helper-методы:
   - `requireGlobalRole`
   - `requireProjectAction`
   - `requireSettingsView`
   - `requireSettingsEdit`
4. Перевести проектные проверки из разрозненных `@PreAuthorize` и runtime-условий в этот слой.

### Phase 3: Protect Project-Scoped Backend APIs

**Goal:** гарантировать team isolation на backend.

Сначала перевести самые критичные места:

1. runtime endpoints в [RuntimeController.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java)
2. project endpoints в [ProjectController.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java)
3. dashboard/overview и gate inbox
4. publication и связанные команды, если они используют project context

Правило: backend не должен возвращать run/gate/project вне команды пользователя.

Дополнение:

1. Перевести фильтрацию в repository/query layer для всех filterable project-scoped сущностей.
2. Для запросов по `runId` и `gateId` всегда резолвить owning `team_id`.
3. Проверить не только detail endpoints, но и:
   - списки;
   - поиск;
   - inbox;
   - overview/dashboard;
   - counts и aggregates.

### Phase 4: Split Settings and Catalog Access by Intent

**Goal:** привести системные разделы к новой модели.

Сделать:

1. `Settings`:
   - read for all authenticated roles;
   - write only for `ADMIN` and `FLOW_CONFIGURATOR`.
2. `Catalog`:
   - read for all authenticated roles;
   - edit/publish only for `ADMIN` and `FLOW_CONFIGURATOR`.
3. Убрать фронтенд-предположения, которые не подтверждены backend policy.

### Phase 5: Enforce Launch Source

**Goal:** закрепить разделение `PRODUCT_OWNER` vs `TEAM_MEMBER`.

Сделать:

1. Выделить два действия:
   - `runs.launch.product_ui`
   - `runs.launch.run_console`
2. Проверять их в backend.
3. На фронтенде:
   - скрыть `run-console` для `PRODUCT_OWNER`;
   - скрыть product launch path для `TEAM_MEMBER`;
   - оставить системным ролям оба пути.

### Phase 6: Frontend Authz Alignment

**Goal:** синхронизировать UI с backend policy.

Сделать:

1. Расширить auth payload и frontend auth context в [AuthContext.jsx](/Users/nick/IdeaProjects/human-guided-development/frontend/src/auth/AuthContext.jsx):
   - `global_role`
   - `team_role`
   - `team_id`
2. Добавить frontend authz helpers вместо точечных inline-условий.
3. Пройтись по страницам:
   - `Projects`
   - `Users`
   - `Settings`
   - `RunConsole`
   - product launch pages
4. Убедиться, что UI скрывает недоступные действия, но основная защита всё равно остаётся на backend.

### Phase 7: Remove Legacy Role Semantics

**Goal:** завершить cutover.

Сделать:

1. Удалить зависимость бизнес-авторизации от legacy `Role`.
2. Оставить legacy mapping только если нужен временный compatibility period.
3. После стабилизации:
   - удалить старые role branches;
   - обновить документацию;
   - обновить seed users и admin UI.

## Risks

| Risk | Why It Matters | Mitigation |
|---|---|---|
| Mixed old/new authz during migration | Можно получить непредсказуемые права | Вести новую матрицу как single source of truth и мигрировать по фазам |
| Frontend-only launch restriction | Ограничение `PRODUCT_OWNER` vs `TEAM_MEMBER` будет обходиться | Проверять `launch source` в backend |
| Overloading `TEAM_MEMBER` with catalog editing | Появится сложный draft domain | Оставить catalog read-only для team roles в V1 |
| Legacy `TECH_APPROVER` semantics lost implicitly | Возможно сломать существующие gate-процессы | Явно описать migration mapping и тесты для gate authorization |
| Missing project/team filters in queries | Утечка чужих runs, gates, projects | Добавить project-scoped authz checks в query layer, не только в controllers |

## Recommendation Summary

Для HGD лучший следующий шаг не в том, чтобы просто "добавить ещё пару ролей", а в том, чтобы:

1. разделить **global roles** и **team roles**;
2. сделать **team ownership** обязательным для проекта;
3. централизовать правила доступа в **action matrix**;
4. закрепить на backend различие между `PRODUCT_OWNER` и `TEAM_MEMBER` по источнику запуска;
5. оставить каталог глобальным и read-only для командных ролей в первой версии.

Именно эта модель даёт нужный сценарий:

- команды работают только со своими проектами;
- у системных ролей остаётся глобальное управление;
- `FLOW_CONFIGURATOR` действительно "почти admin, но без управления пользователями";
- `PRODUCT_OWNER` и `TEAM_MEMBER` расходятся по интерфейсу запуска и при этом не требуют сложного ACL-движка.
