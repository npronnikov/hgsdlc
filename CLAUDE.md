# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

Сначала прочитайте [AGENTS.md](AGENTS.md): это общие инструкции репозитория, включая команды проверок, правила коммитов и ограничения на визуальные артефакты. Этот файл дополняет их контекстом реализации; при изменении общих правил сохраняйте согласованность обоих файлов.

## Проект

Платформа для управляемого выполнения задач кодинг-агентом. Основные сущности:

- **Flow** — граф нод (ai, command, human_approval, human_input, external_gate, terminal)
- **Flow / Skill / Subagent** — версионируемые элементы каталога с lifecycle_status и publication pipeline
- **Project Rules** — bootstrap template правил проекта, материализуемый runtime в файл инструкций выбранного агента
- **Runtime** — выполнение flow с аудитом, гейтами, артефактами
- **Benchmark** — A/B сравнение запусков кодинг-агента

## Стек

- **Backend** — Spring Boot 3.3, Java 21, JPA (Hibernate), Liquibase и PostgreSQL. Изолированные E2E используют H2.
- **Frontend** (`frontend/`): React + TypeScript + Vite; доменная архитектура `src/domains/<name>/<feature>/{api,model,ui,hooks}`, `src/shared`, `src/app`; react-i18next RU/EN, Ant Design, ReactFlow
- **Build**: Gradle (backend), npm (frontend); Java 21, в CI Node 22
- **Auth**: токен-сессии; `admin / admin` — только development seed профиля `local`, первый администратор production создаётся через bootstrap

Карта репозитория и команды проверок приведены в `AGENTS.md`. Playwright и стенд находятся в `testing/e2e/`, тестовые интеграции — в `testing/tools/`. CI находится в `.gitverse/workflows/ci.yml`. Технический контекст изменений описан в `docs/spec/README.md`, `docs/onboarding/developer-onboarding.md` и соответствующих спецификациях в `openspec/`.

## Запуск

Укажите `JAVA_HOME` для Java 21 и подготовьте постоянный ключ, PostgreSQL и workspace. На Linux и WSL соберите process supervisor. [Локальная установка](docs/user-guide/getting-started/local-installation.md)

Команды ниже выполняются из корня репозитория; круглые скобки сохраняют текущий каталог терминала.

```bash
# PostgreSQL + standalone с development seed
docker compose -f deploy/compose.dev.yaml up -d --wait
set -a
. "$HOME/.config/hgsdlc/standalone.dev.env"
set +a
(cd backend && ./gradlew :standalone:bootRun)

# Frontend (TypeScript)
(cd frontend && npm ci && npm run dev)
# → http://localhost:5173, API → http://localhost:8080

# Standalone JAR с frontend
(cd backend && ./gradlew :standalone:bootJar)
# Отдельные JAR для API и worker
(cd backend && ./gradlew :control-plane:bootJar :worker:bootJar)
```

Параметры БД задаются через `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`. Подробности: `docs/user-guide/getting-started/local-installation.md`; production bootstrap — `docs/user-guide/getting-started/docker-installation.md`.

## Тесты

```bash
# Стандартный набор backend; выполнить полностью перед PR (Docker не нужен; PostgreSQL-набор с контейнером — postgresTest ниже)
(cd backend && ./gradlew test)

# Один тест-класс
(cd backend && ./gradlew :standalone:test --tests "ru.hgd.sdlc.auth.AuthControllerTest")

# Один метод
(cd backend && ./gradlew :standalone:test --tests "ru.hgd.sdlc.auth.AuthControllerTest.loginMeLogoutFlow")

# PostgreSQL migration tests (отдельная задача, нужен Docker)
(cd backend && ./gradlew :standalone:postgresMigrationTest)

# PostgreSQL-тесты с контейнером: роли, split HTTP, планировщик, события (нужен Docker; в `test` их нет,
# список классов — postgresTests в backend/build.gradle.kts)
(cd backend && ./gradlew postgresTest)

# Обновить regression snapshots при намеренном изменении API-контракта
(cd backend && ./gradlew :standalone:test --tests "ru.hgd.sdlc.runtime.RuntimeBaselineSnapshotTest" -Druntime.snapshot.update=true)

# Проверки frontend (Vite build сам не запускает typecheck)
(cd frontend && npm test && npm run typecheck && npm run lint)
(cd frontend && npm run build)

# E2E: сначала установить зависимости frontend, затем Playwright
(cd testing/e2e && npm ci && npx playwright install chromium)
# Нужны Java 21 и HGSDLC_SECRET_STORE_ENCRYPTION_KEY
testing/e2e/scripts/run-local.sh
(cd testing/e2e && npm run typecheck)
```

Backend использует JUnit 5, Spring Boot Test/MockMvc, Mockito и ArchUnit. Большинство интеграционных тестов БД работают на H2 в режиме PostgreSQL; тестовый профиль содержит `test / test` (`FLOW_CONFIGURATOR`) и `admin / admin` (`ADMIN`). PostgreSQL-тесты используют Testcontainers: в стандартной задаче `test` они пропускаются без Docker (`disabledWithoutDocker = true`). `ExternalAdapterProjectMigrationPostgresTest` исключён из `test` и запускается отдельно через `postgresMigrationTest`.

Frontend-тесты используют Vitest и Testing Library. E2E-скрипт поднимает изолированный H2 backend с профилем `e2e` и frontend preview; путь отдельного сценария передаётся после `--`. Используйте существующие API fixtures, page objects и `data-testid`; подробности в `testing/e2e/README.md`.

При запросе прогнать E2E следуйте порядку запуска и разбора падений из `AGENTS.md`: после ошибки установите, изменился ли продуктовый контракт, есть ли регрессия продукта, ошибка теста/fixture или проблема окружения. В ответе приведите ожидаемое и фактическое поведение, доказательства, классификацию причины и результат повторной проверки. Не исправляйте тест только ради зелёного статуса.

- Do not create screenshots or screen recordings, or save visual evidence, unless the user explicitly requests it. Report UI verification in text.

## Архитектура выполнения Flow

`RunStepService` в модуле `:worker` продвигает Run по графу и выбирает обработку по `node.kind`. AI- и командные ноды используют `AiNodeExecutionService` и `OwnedCommandNodeExecutionService`. Стратегии агентов лежат в `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/`.
Flow в YAML → `FlowYamlParser` → `FlowModel` (`application/catalog/workflow/result/`).

## Структура пакетов backend (гексагональная архитектура)

```
ru.hgd.sdlc.
  domain/        — JPA-сущности, value objects (без Spring/Jackson)
    catalog/     — skill/, subagent/, workflow/ (FlowVersion и др.)
    execution/   — сущности выполнения (Run, Gate, Artifact, AuditLog)
    auth/  benchmark/  project/  publication/  settings/  ...
  application/   — use cases, порты (port/in, port/out), commands, results
    execution/service/  — RunStepService, AiNodeExecutionService ...
    catalog/  auth/  benchmark/  publication/  settings/  ...
  adapters/
    rest/        — REST-контроллеры (по доменам)
    persistence/ — JPA-репозитории и persistence-адаптеры
    plugin/
      agent/     — ClaudeCodingAgentStrategy, QwenCodingAgentStrategy ...
      shared/    — DefaultWorkspaceAdapter, DefaultProcessExecutionAdapter ...
  bootstrap/     — инициализация приложения (seed-данные, startup)
```

Границы зависимостей проверяются `ArchitectureTest` и `RuntimeArchitectureTest` (ArchUnit):

- `domain` не зависит от Spring/Jackson/application/adapters
- `application` не зависит от adapters/jakarta.persistence/spring.web
- `adapters.rest` не зависит от `adapters.persistence`

## Liquibase — важное правило

**Каждый новый SQL-файл миграции надо регистрировать в:**
`backend/database-schema/src/main/resources/db/changelog/db.changelog-master.yaml`

Файлы нумеруются по порядку: `NNN-description.sql`. Перед созданием миграции определите следующий свободный номер по текущим файлам и master changelog.
Формат файла:

```sql
--liquibase formatted sql
--changeset hgd:NNN-description
...DDL...
```

Hibernate работает в режиме `validate` — если таблица есть в JPA-сущности но не в БД, приложение не стартует.

## Соглашения кода

- Соблюдайте `.editorconfig`: Java/Kotlin — 4 пробела, остальные файлы — 2; UTF-8, без trailing whitespace, с финальной новой строкой
- Контроллеры остаются тонкими; бизнес-правила размещаются в application/domain services. Следуйте структуре DTO и REST mapper соответствующего модуля
- Spring Data JPA интерфейсы и persistence-адаптеры находятся в `adapters/persistence/`; application работает через порты
- Исключения из `ru.hgd.sdlc.domain.shared.*` (NotFoundException, ValidationException, ConflictException, ForbiddenException); пакет `ru.hgd.sdlc.common.*` — легаси, `ArchitectureTest` запрещает на него зависеть
- Общая обработка REST-ошибок — `backend/runtime-composition/src/main/java/ru/hgd/sdlc/adapters/http/GlobalExceptionHandler.java` (`@RestControllerAdvice`); учитывайте существующие обработчики при добавлении новых ошибок
- Frontend: фичи в `frontend/src/domains/<name>/<feature>/` (слои `api/model/ui/hooks`); API через `apiRequest()` из `frontend/src/shared/api/request.ts` (Bearer-токен автоматически). UI обращается к сети через hooks, model не зависит от API-слоя, междоменные импорты идут через публичные экспорты; границы проверяются в `frontend/eslint.config.js`
- Синхронно обновляйте переводы `frontend/src/shared/i18n/locales/{ru,en}.json`; соответствие ключей проверяется тестом

## Соглашение о названиях коммитов

Используется формат Conventional Commits:

```text
<type>(<scope>): <краткое описание>
```

- `type` — один из: `feat`, `fix`, `docs`, `refactor`, `test`, `chore`, `ci`, `ui`
- `scope` — компонент или домен (`flow`, `authz`, `run-code-editor`, `sync`, ...), опционален
- описание — в повелительном наклонении, lowercase кроме имён собственных, без точки в конце
- коммиты атомарные; PR содержит проблему, ключевые изменения, текстовые результаты проверок и ссылку на задачу

Примеры: `feat(authz): add team-scoped access`, `fix(run-code-editor): preserve draft`, `docs: update contributing guide`.

## Частые проблемы

- `Schema-validation: missing table [X]` → SQL-миграция не добавлена в `db.changelog-master.yaml`
- Ошибка `HGSDLC_SECRET_STORE_ENCRYPTION_KEY is required` → задайте сохранённый ключ в окружении процесса backend
- Приложение не стартует на профиле `postgres` → проверьте доступность PostgreSQL и настройки `DB_*`; для локального Compose запустите контейнер
