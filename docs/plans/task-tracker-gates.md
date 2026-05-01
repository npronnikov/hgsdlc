# Task-tracker для гейтов: команды, проекты, персональные задачи

## Контекст

Сейчас гейт адресуется только по строке `assigneeRole` ([GateInstanceEntity.java:47-48](backend/src/main/java/ru/hgd/sdlc/runtime/domain/GateInstanceEntity.java#L47-L48)) — это просто имя глобальной роли. Inbox ([RuntimeQueryService.java:113-127](backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RuntimeQueryService.java#L113-L127)) показывает один и тот же гейт всем юзерам с этой ролью; нет понятия «моя задача», нет персональной ответственности, нет разделения по команде.

Сущности `Team` нет вообще: `team_code` — произвольный VARCHAR на каталожных сущностях, без FK. У `Project` ([Project.java](backend/src/main/java/ru/hgd/sdlc/project/domain/Project.java)) нет ссылки на команду. У `User` нет ни команды, ни командных ролей.

Глобальный `Role` enum содержит только `ADMIN, FLOW_CONFIGURATOR, PRODUCT_OWNER, TECH_APPROVER` — для распределения проектных задач (analyst / architect / developer / tester / team-lead) недостаточно.

**Цель:** ввести лёгкий task-tracker:
- сущности `Team` + `TeamMembership`, привязка `Project → Team`;
- расширить глобальный `Role` enum пятью новыми значениями;
- отдельная таблица `tasks` с собственным жизненным циклом, связанная 1:1 с гейтом;
- при открытии гейта — резолв персонального исполнителя (round-robin) и создание задачи;
- юзер видит экран «Мои задачи», переходит из задачи в гейт;
- при закрытии гейта (approve/rework/submit/cancel) задача автоматически закрывается.

## Архитектурные решения

### 1. Расширение глобального Role enum

В [Role.java](backend/src/main/java/ru/hgd/sdlc/auth/domain/Role.java) добавить 5 значений:
```
ANALYST_APPROVER
ARCHITECT_APPROVER
DEVELOPER_APPROVER
TESTER_APPROVER
TEAM_LEAD
```

Существующие 4 (`ADMIN, FLOW_CONFIGURATOR, PRODUCT_OWNER, TECH_APPROVER`) остаются без изменений. `node.allowed_roles` в YAML может содержать любое из 9 значений.

Влияние на существующий код:
- [Users.jsx:30](frontend/src/pages/Users.jsx#L30) — расширить список + цвета для новых ролей.
- `User.getEffectiveRoles()` / `hasAnyRoleName` — без изменений (работают со строками).
- Нигде в коде нет switch по `Role`, который сломается от расширения.

### 2. Новые сущности

**`teams`:**
| Поле | Тип |
|------|-----|
| `id` | UUID PK |
| `code` | VARCHAR(64) UNIQUE |
| `name` | VARCHAR(255) |
| `lead_user_id` | UUID FK → users |
| `created_at`, `updated_at`, `resource_version` | |

**`team_memberships`:**
| Поле | Тип |
|------|-----|
| `id` | UUID PK |
| `team_id` | UUID FK → teams |
| `user_id` | UUID FK → users |
| `role` | VARCHAR(64) (значение `Role` enum) |
| `created_at` | |
| UNIQUE (`team_id`, `user_id`, `role`) | |

**`tasks` (новая, отдельная сущность):**
| Поле | Тип | Назначение |
|------|-----|-----------|
| `id` | UUID PK | |
| `gate_id` | UUID FK → gate_instances UNIQUE | 1:1 с гейтом |
| `run_id` | UUID FK → runs | для фильтра по run-у |
| `project_id` | UUID FK → projects | для фильтра |
| `team_id` | UUID FK → teams NULL | команда на момент создания |
| `assignee_user_id` | UUID FK → users NULL | персональный исполнитель |
| `assignee_role` | VARCHAR(64) | роль, по которой назначили |
| `status` | VARCHAR(32) | `OPEN, IN_PROGRESS, DONE, CANCELLED` |
| `title` | VARCHAR(255) | человекочитаемый, из node.title или kind |
| `gate_kind` | VARCHAR(64) | `human_input` / `human_approval` |
| `opened_at`, `closed_at` | TIMESTAMP | |
| `decided_by_user_id` | UUID FK → users NULL | кто закрыл |
| `resource_version` | BIGINT | `@Version` |

Индексы: `(assignee_user_id, status)`, `(team_id, status)`, `(gate_id)` UNIQUE, `(run_id)`.

**Расширение `projects`:**
- `team_id UUID FK → teams NULL` — проект без команды работает как legacy fallback.

Миграция: `052-teams-and-tasks.sql`, регистрация в `db.changelog-master.yaml`.

### 3. Алгоритм резолва исполнителя при openGate

Новый `GateAssignmentService` вызывается из [RunStepService.openGate](backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunStepService.java#L590-L609) сразу после создания gate в БД (так как Task ссылается на gate_id):

```
resolveAndCreateTask(run, node, gate):
  team = run.projectId -> project.teamId -> teams
  (assignee, role) = resolve(team, node.allowedRoles)
  taskRepository.save(new Task(gateId=gate.id, runId, projectId, teamId=team?.id,
                                assigneeUserId=assignee, assigneeRole=role,
                                status=OPEN, title=node.title ?: gate.kind,
                                gateKind=gate.kind, openedAt=now))

resolve(team, allowedRoles):
  if team == null: return (null, firstAllowedRole(allowedRoles))                  # legacy
  for role in allowedRoles:
      members = teamMembershipRepo.findByTeamIdAndRole(team.id, role)
      if members non-empty:
          chosen = pickLeastLoaded(members)         # min(open task count); tie-break by membership.created_at
          return (chosen.userId, role)
  if team.leadUserId != null:
      return (team.leadUserId, "TEAM_LEAD")
  return (null, firstAllowedRole(allowedRoles))                                    # last-resort
```

`pickLeastLoaded`: подсчёт `tasks where assignee_user_id = candidate AND status IN (OPEN, IN_PROGRESS)`; минимальный счёт побеждает; tie-break — по `team_memberships.created_at`.

### 4. Авторизация прохождения гейта

[GateDecisionService.enforceGateRole](backend/src/main/java/ru/hgd/sdlc/runtime/application/service/GateDecisionService.java#L657-L662) сейчас допускает любого юзера с глобальной ролью из `allowed_roles`. Новое поведение:
- если у `task` (по `gate_id`) `assigneeUserId != null`:
  - пропускаем только этого юзера, либо ADMIN, либо `TEAM_LEAD` команды (override).
- иначе — старая логика по ролям из `allowed_roles` (legacy для проектов без команды).

### 5. Жизненный цикл Task

Task синхронизируется с гейтом через хук в [RuntimeStepTxService](backend/src/main/java/ru/hgd/sdlc/runtime/application/RuntimeStepTxService.java) (синхронно в той же транзакции, без событий — есть прямая 1:1):

| Действие на гейте | Действие на task |
|-------------------|------------------|
| `openGate` (через GateAssignmentService) | создаётся Task `OPEN` |
| `approveGate` (line 425) | task `DONE`, `closedAt=now`, `decidedBy=actor` |
| `requestRework` (line 457) | task `DONE`, `closedAt=now`, `decidedBy=actor` |
| `submitInput` (line 410) | task `DONE`, `closedAt=now`, `decidedBy=actor` |
| `cancelRun` (line 169) | все open/in_progress task-и run-а → `CANCELLED` |
| `failRun` (line 1037) | все open/in_progress task-и run-а → `CANCELLED` (фикс) |
| `markGateValidationFailed` | task остаётся `OPEN` (валидация не закрывает гейт) |

Переход `OPEN → IN_PROGRESS` — опционально (когда юзер открыл деталку гейта); пока не делаем — задача либо `OPEN`, либо `DONE/CANCELLED`. `IN_PROGRESS` оставляем в enum для будущего расширения.

**Фиксы существующих багов:**
- `cancelRun` сейчас закрывает только первый открытый гейт ([RuntimeStepTxService.java:183-188](backend/src/main/java/ru/hgd/sdlc/runtime/application/RuntimeStepTxService.java#L183-L188)) — переписать на цикл по всем `OPEN_GATE_STATUSES`.
- `failRun` ([RuntimeStepTxService.java:1037-1064](backend/src/main/java/ru/hgd/sdlc/runtime/application/RuntimeStepTxService.java#L1037-L1064)) сейчас не трогает гейты — добавить закрытие в `CANCELLED`.

### 6. API задач

Новый контроллер `TaskController` (`/api/tasks`):
- `GET /api/tasks?scope=mine|team|all&status=open|done|all&projectId=...` — список задач.
  - `mine` (default для не-ADMIN): `assignee_user_id = currentUser`.
  - `team`: задачи в командах, где юзер состоит.
  - `all`: только ADMIN.
- `POST /api/tasks/{id}/reassign` — ADMIN или TEAM_LEAD команды переназначает исполнителя вручную.

Существующий `GET /api/gates/inbox` оставляем для legacy/обратной совместимости, но в UI приоритет даём `/api/tasks`.

### 7. Управление командами

Новые эндпоинты в `TeamController` (`/api/teams`):
- `GET /api/teams` — список (ADMIN + члены команд видят свои).
- `POST /api/teams` — создать (ADMIN).
- `PATCH /api/teams/{id}` — обновить, в т.ч. lead (ADMIN).
- `DELETE /api/teams/{id}` — удалить, если нет проектов (ADMIN).
- `GET /api/teams/{id}/members` — список членов.
- `POST /api/teams/{id}/members` — добавить юзера с ролью (ADMIN/TEAM_LEAD).
- `DELETE /api/teams/{id}/members/{membershipId}` — убрать.

Frontend:
- **`/teams`** — список команд (ADMIN).
- **`/teams/:id`** — деталка с участниками.
- **`Projects.jsx`** — селектор команды при create/update проекта.
- **`MyTasks.jsx`** — primary inbox для всех ролей кроме PO. Колонки: Проект, Команда, Гейт, Открыта, Статус, кнопка «Открыть гейт» → ведёт на `/gate-input` или `/gate-approval` с нужными query-params.
- **`AppShell.jsx`** — пункты «Мои задачи», «Команды» (ADMIN).
- **`Users.jsx`** — обновить список ролей с цветами.

### 8. Что НЕ делаем

- Не убираем `assigneeRole` из `gate_instances` — это поле остаётся для legacy `/gates/inbox`. Но оно становится «информационным» — единственный источник правды по назначению — `tasks`.
- Не делаем re-assign задач при изменении состава команды (кто был назначен — тот и остаётся; ADMIN/TEAM_LEAD reassign-ят вручную).
- Не вводим broadcast (несколько assignee на одну задачу) — single assignee, round-robin.
- Не трогаем `team_code` на skill/rule/flow — это отдельный namespace для каталога, не связан с runtime team.
- Не вводим due-date / приоритеты в первой итерации.

## Файлы к изменению

**Backend (новые):**
- `backend/src/main/java/ru/hgd/sdlc/team/domain/Team.java`, `TeamMembership.java`.
- `backend/src/main/java/ru/hgd/sdlc/team/repository/TeamRepository.java`, `TeamMembershipRepository.java`.
- `backend/src/main/java/ru/hgd/sdlc/team/application/TeamService.java`.
- `backend/src/main/java/ru/hgd/sdlc/team/api/TeamController.java`.
- `backend/src/main/java/ru/hgd/sdlc/task/domain/Task.java`, `TaskStatus.java`.
- `backend/src/main/java/ru/hgd/sdlc/task/repository/TaskRepository.java`.
- `backend/src/main/java/ru/hgd/sdlc/task/application/TaskService.java`.
- `backend/src/main/java/ru/hgd/sdlc/task/api/TaskController.java`.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/GateAssignmentService.java`.
- `backend/src/main/resources/db/changelog/052-teams-and-tasks.sql` + регистрация.

**Backend (изменения):**
- [Role.java](backend/src/main/java/ru/hgd/sdlc/auth/domain/Role.java) — 5 новых значений.
- [Project.java](backend/src/main/java/ru/hgd/sdlc/project/domain/Project.java) — поле `teamId`.
- [ProjectController.java](backend/src/main/java/ru/hgd/sdlc/project/api/ProjectController.java) и `ProjectService` — `teamId` в create/update + валидация.
- [RunStepService.java](backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunStepService.java) — после `openGate` вызвать `GateAssignmentService.resolveAndCreateTask(...)`.
- [RuntimeStepTxService.java](backend/src/main/java/ru/hgd/sdlc/runtime/application/RuntimeStepTxService.java) — в `approveGate/requestRework/submitInput` синхронно закрывать `Task`; пофиксить `cancelRun` (все гейты + все задачи) и `failRun` (закрывать гейты + задачи).
- [GateDecisionService.java](backend/src/main/java/ru/hgd/sdlc/runtime/application/service/GateDecisionService.java) — `enforceGateRole` учитывает task.assigneeUserId.

**Frontend (новые):**
- `frontend/src/pages/Teams.jsx`, `TeamDetail.jsx`.
- `frontend/src/pages/MyTasks.jsx`.

**Frontend (изменения):**
- [AppShell.jsx](frontend/src/components/AppShell.jsx) — пункты «Мои задачи» и «Команды».
- [Projects.jsx](frontend/src/pages/Projects.jsx) — селектор команды.
- [Users.jsx](frontend/src/pages/Users.jsx) — расширить список ролей с цветами (`ANALYST_APPROVER` и т.д.).
- [NodeEditPanel.jsx:25-26](frontend/src/pages/NodeEditPanel.jsx#L25-L26) — выпадающий список `allowed_roles` показывает все 9 ролей.
- [App.jsx](frontend/src/App.jsx) — маршруты `/teams`, `/teams/:id`, `/my-tasks`.

**Тесты:**
- `TeamServiceTest`, `TeamControllerTest` — CRUD команд и членств, валидация (нельзя удалить команду с проектами; уникальность memberships).
- `GateAssignmentServiceTest` — все ветки резолва (нет команды → fallback; нашёл по роли; round-robin tie-break; team-lead fallback; last-resort).
- Интеграционный тест в `runtime/` — гейт открывается → создаётся task с правильным `assignee_user_id`.
- `GateDecisionServiceTest` — task assignee пропускает только нужного юзера + ADMIN + TEAM_LEAD.
- `RuntimeStepTxServiceTest` — approve закрывает task; `cancelRun` отменяет все task-и run-а; `failRun` отменяет все task-и run-а.
- `TaskControllerTest` — `scope=mine|team|all`, reassign по правам.

## Verification

1. **Расширение ролей**: миграция БД + старт приложения (Hibernate `validate`) — без ошибок. `Users.jsx` показывает все 9 ролей.
2. **Создание команды**: ADMIN на `/teams` создаёт `BACKEND-A` с лидом, добавляет developer-а с `DEVELOPER_APPROVER` и tester-а с `TESTER_APPROVER`. Привязывает проект `Demo` к команде в `Projects`.
3. **Назначение по проектной роли**: запуск flow с гейтом `allowed_roles: [DEVELOPER_APPROVER]` → в `tasks` создалась запись с `assignee_user_id` = developer-юзер.
4. **`/my-tasks`** developer-а: видит свою задачу. Tester в той же команде задачу НЕ видит.
5. **Round-robin**: добавить второго developer-а, прогнать два flow → задачи разошлись по обоим (по open task count).
6. **Team-lead fallback**: убрать всех developer-ов из команды → следующий гейт `[DEVELOPER_APPROVER]` создаёт task на лида с `assignee_role=TEAM_LEAD`.
7. **Legacy-проект без команды**: проект без `teamId` → task создаётся с `assignee_user_id=null` и `assignee_role=DEVELOPER_APPROVER`; в `/my-tasks` он не виден, но `/gates/inbox` (legacy) показывает его всем юзерам с этой ролью.
8. **Авто-закрытие**: developer открывает task → попадает в гейт → апрувит. Task `DONE`, `decidedBy=developer.id`. В `/my-tasks` исчезла.
9. **Cancel/fail run**: открыто 2 гейта → `cancelRun` (или fail) → обе task-и `CANCELLED`, оба гейта `CANCELLED`.
10. **Reassign**: TEAM_LEAD на странице задачи переназначает на другого юзера → `assignee_user_id` обновился.
11. **Тесты**: `cd backend && ./gradlew test` зелёные.
