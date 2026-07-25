# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Проект

Платформа для управляемого выполнения задач кодинг-агентом. Основные сущности:
- **Flow** — граф нод (ai, command, human_approval, human_input, terminal)
- **Rule / Skill** — элементы каталога с lifecycle_status и publication pipeline
- **Runtime** — выполнение flow с аудитом, гейтами, артефактами
- **Benchmark** — A/B сравнение запусков кодинг-агента

## Стек

- **Backend**: Spring Boot 3.3 / Java 21, JPA (Hibernate), Liquibase, PostgreSQL (профиль `postgres`) / H2 (дефолт)
- **Frontend**: React + Vite, JSX, без TypeScript; библиотеки — Ant Design, ReactFlow
- **Frontend v2** (`frontend2/`): TypeScript + Vite; доменная архитектура `domains/<name>/<feature>/{api,model,ui,hooks}`; i18n-каркас (react-i18next RU/EN) с локализацией shell (навигация/хлебные крошки); те же Ant Design / ReactFlow. Запускается параллельно `frontend/` на порту 5174.
- **Build**: Gradle (backend), npm (frontend)
- **Auth**: токен-сессии, seed-пользователь `admin / admin`

## Запуск

```bash
# PostgreSQL (основной режим)
docker compose -f deploy/compose.dev.yaml up -d
cd backend && SPRING_PROFILES_ACTIVE=postgres ./gradlew bootRun

# H2 (без Docker)
cd backend && ./gradlew bootRun

# Frontend
cd frontend && npm run dev
# → http://localhost:5173, API → http://localhost:8080

# Frontend v2 (TypeScript)
cd frontend2 && npm run dev
# → http://localhost:5174; typecheck: npm run typecheck
```

## Тесты

```bash
# Все тесты backend (H2 in-memory, профиль test)
cd backend && ./gradlew test

# Один тест-класс
./gradlew test --tests "ru.hgd.sdlc.auth.AuthControllerTest"

# Один метод
./gradlew test --tests "ru.hgd.sdlc.auth.AuthControllerTest.loginSuccess"

# Обновить snapshot для regression-тестов
./gradlew test -Druntime.snapshot.update=true
```

Тесты используют `@SpringBootTest` + `MockMvc` + H2 в режиме PostgreSQL. Тестовый пользователь: `test / test` (роль `FLOW_CONFIGURATOR`). TestContainers не используется — только embedded H2.

## Архитектура выполнения Flow

`RunStepService` (`application/execution/service/`) — ядро исполнения; итерирует граф пошагово.  
Маршрутизация нод: `NodeExecutionRouter` диспетчеризует выполнение по стратегии на основе `node.kind`:

| kind | исполнитель |
|------|-------------|
| `ai` | `AiNodeExecutor` → стратегии `ClaudeCodingAgentStrategy` / `QwenCodingAgentStrategy` / `GigacodeCodingAgentStrategy` |
| `command` | `CommandNodeExecutor` |
| `human_approval` | `HumanApprovalNodeExecutor` (создаёт гейт, ждёт решения) |
| `human_input` | `HumanInputNodeExecutor` (создаёт гейт, ждёт данных) |
| `terminal` | завершение flow |

Исполнители нод живут в `adapters/plugin/executor/`, стратегии агентов — в `adapters/plugin/agent/`.  
Flow в YAML → `FlowYamlParser` → `FlowModel` (`domain/catalog/workflow/`).

## Структура пакетов backend (гексагональная архитектура)

```
ru.hgd.sdlc.
  domain/        — JPA-сущности, value objects (без Spring/Jackson)
    catalog/     — rule/, skill/, workflow/ (FlowVersion и др.)
    execution/   — сущности выполнения (Run, Gate, Artifact, AuditLog)
    auth/  benchmark/  project/  publication/  settings/  ...
  application/   — use cases, порты (port/in, port/out), commands, results
    execution/service/  — RunStepService, NodeExecutionRouter, GateDecisionService ...
    catalog/  auth/  benchmark/  publication/  settings/  ...
  adapters/
    rest/        — REST-контроллеры (по доменам)
    persistence/ — JPA-репозитории и persistence-адаптеры
    plugin/
      executor/  — AiNodeExecutor, CommandNodeExecutor, HumanApprovalNodeExecutor ...
      agent/     — ClaudeCodingAgentStrategy, QwenCodingAgentStrategy ...
      shared/    — DefaultWorkspaceAdapter, DefaultProcessExecutionAdapter ...
  bootstrap/     — инициализация приложения (seed-данные, startup)
```

Слоёвые правила принудительно проверяются тестом `ArchitectureTest` (ArchUnit):
- `domain` не зависит от Spring/Jackson/application/adapters
- `application` не зависит от adapters/jakarta.persistence/spring.web
- `adapters.rest` не зависит от `adapters.persistence`

## Liquibase — важное правило

**Каждый новый SQL-файл миграции надо регистрировать в:**
`backend/src/main/resources/db/changelog/db.changelog-master.yaml`

Файлы нумеруются по порядку: `NNN-description.sql`. Текущий максимум — `051`.
Формат файла:
```sql
--liquibase formatted sql
--changeset hgd:NNN-description
...DDL...
```

Hibernate работает в режиме `validate` — если таблица есть в JPA-сущности но не в БД, приложение не стартует.

## Соглашения кода

- Контроллеры возвращают `record`-типы прямо внутри класса контроллера (не отдельные файлы)
- Репозитории — Spring Data JPA интерфейсы
- Исключения из `ru.hgd.sdlc.common.*` (NotFoundException, ValidationException, ConflictException, ForbiddenException)
- `@ExceptionHandler` локально в контроллере, не глобальный `@ControllerAdvice`
- Frontend: компоненты в `frontend/src/components/`, страницы в `frontend/src/pages/`
- Frontend API-запросы идут через `apiRequest()` из `frontend/src/api/request.js` — добавляет Bearer-токен автоматически
- Frontend v2: фичи в `frontend2/src/domains/<name>/<feature>/` (слои `api/model/ui/hooks`); API через `apiRequest()` из `frontend2/src/shared/api/request.ts`; есть `npm run typecheck` (`tsc --noEmit`); машинные границы импортов — в `frontend2/eslint.config.js`

## Соглашение о названиях коммитов

Используется формат Conventional Commits:

```text
<type>(<scope>): <краткое описание>
```

- `type` — один из: `feat`, `fix`, `docs`, `refactor`, `test`, `chore`, `ci`, `ui`
- `scope` — компонент или домен (`flow`, `authz`, `run-code-editor`, `sync`, ...), опционален
- описание — в повелительном наклонении, без точки в конце

Примеры: `feat(authz): add team-scoped access`, `fix(run-code-editor): preserve draft`, `docs: update contributing guide`.

## Частые проблемы

- `Schema-validation: missing table [X]` → SQL-миграция не добавлена в `db.changelog-master.yaml`
- Приложение не стартует на профиле `postgres` без запущенного Docker-контейнера с PG
