# План реализации: трансформация backend в Clean Architecture (один Gradle-модуль)

## Краткое резюме
Цель: перевести `backend` на структуру `domain / application / adapters / bootstrap` без разделения на отдельные Gradle-модули, с унификацией HTTP-ответов через `ApiResponse<T>/ApiError` и синхронным обновлением тестов.  
Миграция выполняется итерационно по доменам, с жёсткими архитектурными проверками (ArchUnit), smoke/integration тестами и короткими PR-срезами, чтобы на каждом шаге проект оставался рабочим.  
Ключевой компромисс: доменные классы сохраняют JPA-аннотации (domain class = JPA entity), а инфраструктурная зависимость изолируется правилами импортов и транзакционными границами в persistence-адаптерах.

## Контекст и фактический объём
- Текущая структура: вертикальные домены (`auth`, `flow`, `runtime`, `rule`, `skill`, `project`, `benchmark`, `publication`, `settings`) с подпакетами `api/application/domain/infrastructure`.
- Обнаружено в коде:
  - `runtime`: 79 Java-классов (самый рискованный контур).
  - Контроллеров: 14.
  - Локальных `@ExceptionHandler`: 30.
  - Тестов в `backend/src/test/java`: 21.
  - ArchUnit уже подключён в `backend/build.gradle.kts`; есть `RuntimeArchitectureTest`.
- Ограничение: всё остаётся одним модулем `backend`, меняются пакеты и wiring.

## Архитектурные решения
- **Решение 1: пакетная Clean Architecture внутри монолита**  
  Не вводим multi-module сейчас, чтобы не разрывать сборку и не усложнять релизный контур.
- **Решение 2: JPA-аннотации остаются в `domain`**  
  Не вводим отдельные `*Entity` и `*EntityMapper`; снижаем объём миграции и риск потери логики при дублировании моделей.
- **Решение 3: `application` содержит бизнес-логику и транзакционные границы**  
  Use case/application service слои остаются независимыми от Web/JPA/persistence-реализаций; `@Transactional` на уровне application service допускается.
- **Решение 4: миграция по волнам риска**  
  Сначала shared + API error handling + простые домены (`settings`, `project`), затем `auth/catalog/workflow`, и последним `runtime/execution`.
- **Решение 5: правило “compile green после каждого шага”**  
  Каждая фаза завершается `compileJava + test` (или целевыми integration тестами), чтобы не накапливать сломанный код.

---

## Целевая структура пакетов

```text
ru.hgd.sdlc
├─ domain
│  ├─ auth
│  ├─ execution
│  ├─ workflow
│  ├─ catalog
│  │  ├─ rule
│  │  └─ skill
│  ├─ project
│  ├─ benchmark
│  ├─ publication
│  ├─ settings
│  ├─ idempotency
│  ├─ dashboard
│  └─ shared
├─ application
│  ├─ auth
│  ├─ execution
│  │  ├─ start
│  │  ├─ approve
│  │  ├─ cancel
│  │  ├─ find
│  │  └─ list
│  ├─ workflow
│  ├─ catalog
│  │  ├─ rule
│  │  └─ skill
│  ├─ project
│  ├─ benchmark
│  ├─ publication
│  ├─ settings
│  ├─ idempotency
│  ├─ dashboard
│  └─ shared
├─ adapters
│  ├─ rest
│  ├─ persistence
│  └─ plugin
└─ bootstrap
```

## Правила зависимостей (обязательные)
1. `domain` не зависит от Spring/Web/Jackson.
2. `application` зависит от `domain` и своих портов (без Web/JPA/adapters), `@Transactional` на application service допустим.
3. `adapters` реализуют порты `application`.
4. `bootstrap` связывает всё через DI.

---

## Шаги реализации

### Шаг 0 — Базовые guardrails и freeze API (сложность: medium)
**Цель**: зафиксировать поведение до миграции и включить автоматический контроль архитектурных нарушений.

**Файлы**:
- `backend/build.gradle.kts` — проверить актуальность ArchUnit и test tooling.
- `backend/src/test/java/ru/hgd/sdlc/ArchitectureTest.java` — создать общий ArchUnit-каркас по `ru.hgd.sdlc`.
- `backend/src/test/java/ru/hgd/sdlc/api/ApiSmokeTest.java` — добавить smoke-покрытие ключевых endpoint’ов.
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeArchitectureTest.java` — оставить как локальный инвариант `runtime` до полной миграции.

**Детали реализации**:
- Добавить 3 базовых правила ArchUnit:
  - `domain` без Spring/Jackson.
  - `application` без `jakarta.persistence`, `org.springframework.web`, `..adapters..`.
  - контроллеры не зависят от `adapters.persistence`.
- Зафиксировать baseline текущих API и подготовить smoke-проверки для нового единого формата `ApiResponse<T>/ApiError`.

**Зависит от**: нет.

**Проверка**:
- `cd backend && ./gradlew test --tests '*ArchitectureTest'`
- `cd backend && ./gradlew test --tests '*ApiSmokeTest'`

---

### Шаг 1 — Создание каркаса целевых пакетов и migration map (сложность: low)
**Цель**: подготовить скелет новой структуры и явную карту “старый пакет → новый пакет”.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/domain/` (новые пакеты по доменам).
- `backend/src/main/java/ru/hgd/sdlc/application/` (новые пакеты use case + shared ports).
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/`
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/`
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/`
- `backend/src/main/java/ru/hgd/sdlc/bootstrap/`

**Детали реализации**:
- Добавить `package-info.java` (или маркерные классы) для читаемости и stable imports.
- Зафиксировать таблицу миграции:
  - `rule + skill -> domain/catalog + application/catalog`
  - `runtime -> domain/execution + application/execution + adapters/plugin`
  - `idempotency -> domain/idempotency + application/idempotency + adapters/persistence/idempotency`
  - `dashboard -> domain/dashboard + application/dashboard + adapters/rest/dashboard`
  - `platform -> bootstrap`

**Зависит от**: шаг 0.

**Проверка**:
- `cd backend && ./gradlew compileJava`

---

### Шаг 2 — Shared kernel: исключения и общие порты (сложность: medium)
**Цель**: вынести сквозные контракты в `domain.shared` и `application.shared`, чтобы остальные домены мигрировали через стабильные зависимости.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/common/*` -> `backend/src/main/java/ru/hgd/sdlc/domain/shared/*`
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/port/*` -> `backend/src/main/java/ru/hgd/sdlc/application/shared/*`
- Места использования в сервисах/контроллерах.

**Детали реализации**:
- Перенести и унифицировать:
  - `EntityNotFoundException`, `ValidationException`, `ConflictException`, `ForbiddenException`.
  - `IdentityPort`, `ClockPort`, `WorkspacePort`, `ProcessExecutionPort`.
- Удалить обратные ссылки из shared на конкретные домены.

**Зависит от**: шаг 1.

**Проверка**:
- `cd backend && ./gradlew compileJava`
- `cd backend && ./gradlew test --tests '*RuntimeArchitectureTest'`

---

### Шаг 3 — adapters/rest: единый error handling и envelope (сложность: medium)
**Цель**: централизовать HTTP edge и убрать дублирующийся error mapping в контроллерах.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/GlobalExceptionHandler.java` (новый).
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/ApiResponse.java` (новый).
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/ApiError.java` (новый).
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/idempotency/IdempotencyInterceptor.java` (новый).
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/idempotency/Idempotent.java` (новый marker annotation).
- `backend/src/main/java/ru/hgd/sdlc/bootstrap/WebMvcConfig.java` (регистрация interceptor).
- Контроллеры:
  - `auth/api/*Controller.java`
  - `flow/api/FlowController.java`
  - `runtime/api/RuntimeController.java`
  - `rule/api/*Controller.java`
  - `skill/api/*Controller.java`
  - `project/api/ProjectController.java`
  - `benchmark/api/BenchmarkController.java`
  - `settings/api/SettingsController.java`
  - `publication/api/PublicationController.java`
  - `dashboard/api/OverviewController.java`
  - `api/HealthController.java`

**Детали реализации**:
- Удалить локальные `@ExceptionHandler` из контроллеров.
- Ввести единый формат ответа:
  - `ApiResponse<T>` для success.
  - `ApiError` для ошибок.
- Добавить по домену `*WebMapper`, чтобы контроллеры не занимались ручным mapping.
- Ввести `IdempotencyInterceptor` в `adapters.rest`: он проверяет `Idempotency-Key`, считает request hash и делегирует проверку/replay в `application.idempotency`.
- Контроллеры с идемпотентными write-endpoint'ами пометить `@Idempotent`; прямые вызовы idempotency-сервиса из контроллеров убрать.
- Обновить API/smoke/integration тесты под новый формат ответов.

**Зависит от**: шаг 2.

**Проверка**:
- `cd backend && ./gradlew test --tests '*ApiSmokeTest'`
- `cd backend && ./gradlew test`

---

### Шаг 4 — Волна low-risk доменов: settings + project (сложность: medium)
**Цель**: обкатать шаблон миграции на наименее связанном коде.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/settings/**` -> `domain/settings`, `application/settings`, `adapters/*`
- `backend/src/main/java/ru/hgd/sdlc/project/**` -> `domain/project`, `application/project`, `adapters/*`

**Детали реализации**:
- Domain:
  - переместить сущности в `domain.settings` / `domain.project` (JPA остаётся на классах).
- Application:
  - ввести use case интерфейсы + command/query/result.
  - ввести `SettingsRepository` / `ProjectRepository` порты.
- Persistence:
  - `JpaRepository` + `*RepositoryImpl` в `adapters.persistence`.
  - транзакционные границы фиксируются на уровне application service; адаптеры остаются слоем доступа к данным.
- Rest:
  - контроллеры в `adapters.rest.settings|project`.

**Зависит от**: шаг 3.

**Проверка**:
- `cd backend && ./gradlew compileJava`
- `cd backend && ./gradlew test --tests '*Settings*' --tests '*Project*'`

---

### Шаг 5 — Волна medium-risk доменов: auth + catalog (rule/skill) (сложность: high)
**Цель**: мигрировать безопасность и каталог правил/скиллов с сохранением контрактов API.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/auth/**`
- `backend/src/main/java/ru/hgd/sdlc/rule/**`
- `backend/src/main/java/ru/hgd/sdlc/skill/**`

**Детали реализации**:
- Объединить `rule` + `skill` в `domain.catalog` / `application.catalog`.
- Внутри `catalog` сохранить подпакеты:
  - `domain.catalog.rule` и `domain.catalog.skill`
  - `application.catalog.rule` и `application.catalog.skill`
- В `application.auth` и `application.catalog` ввести явные use case’ы и репозиторные порты:
  - `UserRepository`
  - `RuleRepository`
  - `SkillRepository`
- Проверить зависимости security-контура: auth не должен тянуть `adapters.persistence` напрямую.

**Зависит от**: шаг 4.

**Проверка**:
- `cd backend && ./gradlew test --tests '*Auth*' --tests '*Rule*' --tests '*Skill*'`
- `cd backend && ./gradlew test --tests '*ArchitectureTest'`

---

### Шаг 6 — Волна medium-risk доменов: workflow + publication + benchmark + dashboard (сложность: high)
**Цель**: завершить миграцию доменов, на которые опирается execution/runtime.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/flow/**`
- `backend/src/main/java/ru/hgd/sdlc/publication/**`
- `backend/src/main/java/ru/hgd/sdlc/benchmark/**`
- `backend/src/main/java/ru/hgd/sdlc/dashboard/**`

**Детали реализации**:
- `flow` -> `domain.workflow` + `application.workflow`:
  - `SaveFlowUseCase`, `FindFlowUseCase`, `ListFlowsUseCase`, `ArchiveFlowUseCase`.
- Публикацию и бенчмарки перевести в аналогичный шаблон use case + repository port + adapter impl.
- `dashboard` перевести в `application.dashboard` + `adapters.rest.dashboard` как query/read-контур.
- Проверить, что к `execution` остаются только зависимости через `application` контракты.

**Зависит от**: шаг 5.

**Проверка**:
- `cd backend && ./gradlew test --tests '*Flow*' --tests '*Publication*' --tests '*Benchmark*'`

---

### Шаг 7 — Волна high-risk: runtime -> execution + adapters/plugin (сложность: high)
**Цель**: мигрировать самый сложный контур (`79` классов) последним, когда базовые контракты уже стабилизированы.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/runtime/domain/**` -> `domain/execution/**`
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/**` -> `application/execution/**`
- `backend/src/main/java/ru/hgd/sdlc/runtime/infrastructure/**` -> `adapters/persistence/execution` и `adapters/plugin/**`

**Детали реализации**:
- Разбить `RuntimeCommandService` и `RuntimeQueryService` на use case пакеты:
  - `start`, `approve`, `rework`, `input`, `cancel`, `find`, `list`, `audit`.
- Порты:
  - перенос общих портов уже в `application.shared`.
  - `CodingAgentStrategy` -> `CodingAgentPort` (в `application`).
- Плагины:
  - `Claude/Gigacode/Qwen` стратегии -> `adapters.plugin.agent`.
  - `NodeExecutor` реализации -> `adapters.plugin.executor`.

**Зависит от**: шаг 6.

**Проверка**:
- `cd backend && ./gradlew test --tests '*Runtime*'`
- `cd backend && ./gradlew test --tests '*RuntimeArchitectureTest'`

---

### Шаг 8 — adapters/persistence: завершение репозиториев + перенос idempotency (сложность: medium)
**Цель**: привести репозитории к единому паттерну adapter-слоя и завершить перенос `idempotency` в целевую структуру.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/**`
- `backend/src/main/java/ru/hgd/sdlc/idempotency/**`
- Use case/application service реализации в `application/**`.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/idempotency/**`

**Детали реализации**:
- На каждый `application.*Repository` порт:
  - `*JpaRepository` (Spring Data interface).
  - `*RepositoryImpl` (`@Repository`, `@Transactional`) как bridge.
- Сохранить/настроить `@Transactional` на application service, включая сценарии с `REQUIRES_NEW` при необходимости.
- Перенести `idempotency` в `domain/application/adapters` и завершить интеграцию через `IdempotencyInterceptor` (контроллеры остаются без idempotency-оркестрации).

**Зависит от**: шаг 7.

**Проверка**:
- `cd backend && ./gradlew test --tests '*Integration*'`
- `cd backend && ./gradlew test`

---

### Шаг 9 — bootstrap: единое DI wiring и конфигурация входа (сложность: medium)
**Цель**: собрать wiring в одном месте и убрать “размазанные” конфигурации.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/HgdSdlcApplication.java` -> `bootstrap/HgdSdlcApplication.java`
- `backend/src/main/java/ru/hgd/sdlc/platform/config/**` -> `bootstrap/**`
- `backend/src/main/java/ru/hgd/sdlc/platform/web/**` -> `bootstrap/**` или `adapters/rest/**`
- `backend/src/main/java/ru/hgd/sdlc/bootstrap/*Config.java` (новые явные бин-конфигурации).

**Детали реализации**:
- Явно связать адаптеры с портами:
  - `RunRepositoryImpl -> RunRepository`
  - `ClaudeAgentAdapter -> CodingAgentPort`
  - и аналогично по доменам.
- Убедиться, что `application` классы не требуют Spring-аннотаций для работы (где возможно).

**Зависит от**: шаг 8.

**Проверка**:
- `cd backend && ./gradlew bootRun` (локальный профиль)
- `cd backend && ./gradlew test`

---

### Шаг 10 — Финальная очистка и включение строгих правил (сложность: medium)
**Цель**: удалить старую структуру и запретить архитектурный регресс.

**Файлы**:
- Удаляем старые пакеты после полного переноса:
  - `auth/`, `flow/`, `runtime/`, `rule/`, `skill/`, `project/`, `benchmark/`, `publication/`, `settings/`, `common/`, `platform/`, `dashboard/`, `idempotency/`
- `backend/src/test/java/ru/hgd/sdlc/ArchitectureTest.java` — включить полный набор правил.

**Детали реализации**:
- Включить финальные ArchUnit-правила для:
  - слоя `domain`,
  - слоя `application`,
  - запрета прямой зависимости контроллеров от persistence.
- Удалить временные адаптационные классы/alias-пакеты.

**Зависит от**: шаг 9.

**Проверка**:
- `cd backend && ./gradlew clean test`
- `cd backend && ./gradlew build`

---

## Детализация критических направлений

### 1) Контракт `ApiResponse<T>/ApiError` (обязательный target)
**Цель**: зафиксировать единый и проверяемый API-формат до массового переноса контроллеров.

**Целевой формат success**:
```json
{
  "status": "ok",
  "data": { "...": "domain payload" },
  "meta": {
    "traceId": "optional",
    "timestamp": "2026-05-03T12:34:56Z"
  }
}
```

**Целевой формат error**:
```json
{
  "status": "error",
  "error": {
    "code": "validation_error",
    "message": "Human-readable message",
    "details": { "...": "optional" }
  },
  "meta": {
    "traceId": "optional",
    "timestamp": "2026-05-03T12:34:56Z"
  }
}
```

**Правила применения**:
- `2xx` ответы возвращают `ApiResponse<T>`, **кроме** `204 No Content`.
- Для операций без тела ответа использовать `204 No Content` без body (без `ApiResponse<Void>`).
- `4xx/5xx` ответы всегда возвращают `ApiError` из `GlobalExceptionHandler`.
- Коды HTTP сохраняются по бизнес-семантике endpoint’ов; меняется только envelope.
- Все DTO контроллеров остаются в `adapters.rest.*` и маппятся через `*WebMapper`.

**Матрица миграции контрактов (вести и обновлять в PR-2/PR-3)**:
| Endpoint | Старый success body | Новый success body | Старый error body | Новый error body | Тест |
|----------|---------------------|--------------------|-------------------|------------------|------|
| `POST /api/runs` | `RunCreateResponse` | `ApiResponse<RunCreateResponse>` | `String` | `ApiError` | `RuntimeApiContractTest` |
| `POST/PUT` rule/skill/flow draft endpoints | `DTO`/`void` | `ApiResponse<DTO|Void>` | `String` | `ApiError` | `ApiSmokeTest` + domain tests |
| `DELETE` endpoints (logout/delete/archive-draft) | `void` | `204 No Content` (empty body) | `String` | `ApiError` | `ApiSmokeTest` + domain tests |
| `GET /api/overview` | `OverviewResponse` | `ApiResponse<OverviewResponse>` | n/a | `ApiError` (если исключение) | `ApiSmokeTest` |

### 2) Стратегия миграции тестов (по PR)
**Цель**: исключить «серую зону», где код уже мигрирован, а тестовый слой проверяет старый контракт.

**PR-1 (шаги 0-2)**:
- Добавить `ArchitectureTest`.
- Добавить/обновить `ApiSmokeTest` как baseline текущего поведения + заготовки под envelope.

**PR-2 (шаг 3)**:
- Полный перевод smoke/API-контрактных тестов на `ApiResponse<T>/ApiError`.
- Удалить проверки старого формата ошибок (`String` body).

**PR-3..PR-7 (шаги 4-8)**:
- На каждый мигрируемый домен: обновление unit/integration тестов в том же PR.
- Для runtime: сохранить отдельные регрессионные тесты (`Runtime*Test`) и обновить сериализацию ответов.

**PR-8 (шаги 9-10)**:
- Полный прогон `clean test` + финальные ArchUnit правила.
- Удаление legacy-тестов, проверяющих старые пакеты/контракты.

**Обязательный чеклист для каждого PR**:
- `./gradlew compileJava`
- `./gradlew test`
- Обновлены тесты именно для изменённых endpoint’ов/сервисов.
- Нет падений из-за смешения старого и нового API-envelope.

### 3) Транзакционная политика на уровне `application service`
**Цель**: формализовать единые правила использования `@Transactional`, чтобы избежать случайного поведения.

**Политика**:
- Query use case/service: `@Transactional(readOnly = true)` где есть доступ к БД.
- Командные use case/service: `@Transactional` (default propagation).
- Сценарии шаговой оркестрации runtime/idempotency: допускается `@Transactional(propagation = REQUIRES_NEW)` по явному обоснованию.
- В `domain` транзакционные аннотации запрещены.
- В `adapters.persistence` остаются только repository-реализации и Spring Data interfaces; бизнес-оркестрация не переносится туда.

**Мини-матрица для фиксации в миграции**:
| Контур | Тип операции | Транзакционный режим |
|--------|--------------|----------------------|
| `application.execution.*` | lifecycle/step mutations | `REQUIRED` или `REQUIRES_NEW` (точечно) |
| `application.idempotency.*` | key reservation + replay | `REQUIRED`, при конфликтных сценариях допустим `REQUIRES_NEW` |
| `application.*` query services | read models/list/find | `readOnly = true` |

### 4) Mini-wave для `idempotency` и `dashboard`
**Цель**: явно спланировать перенос двух контуров, чтобы не потерять функциональность к финальной очистке.

**4.1 `idempotency` (выполняется в шаге 8)**:
- `domain.idempotency`: `IdempotencyRecord` и связанные value/enum (если есть).
- `application.idempotency`: `IdempotencyService` + порт репозитория.
- `adapters.persistence.idempotency`: `IdempotencyJpaRepository` + bridge impl.
- `adapters.rest.idempotency`: `IdempotencyInterceptor` + `@Idempotent` annotation + web-конвертер replay-ответа в `ApiResponse<T>/ApiError`.
- `bootstrap`: регистрация interceptor и whitelist idempotent endpoint’ов.

**Acceptance criteria (`idempotency`)**:
- Повтор запроса с тем же payload возвращает сохранённый response.
- Повтор с другим payload возвращает `ApiError` с конфликтом.
- Regression smoke покрывает минимум `POST /api/runs` + один из draft publish endpoints.
- Контроллеры runtime/rule/skill/flow не содержат явной idempotency-логики; она централизована в interceptor + application service.

**4.2 `dashboard` (выполняется в шаге 6)**:
- `domain.dashboard`: read-модели/VO для overview (по необходимости).
- `application.dashboard`: query service/use case для агрегации overview-данных.
- `adapters.rest.dashboard`: `OverviewController` + web mapper + новый envelope.

**Acceptance criteria (`dashboard`)**:
- `GET /api/overview` возвращает `ApiResponse<OverviewResponse>`.
- Метрики/health/recent_runs/gate_inbox по составу данных эквивалентны baseline до миграции.

---

## План поставки по PR (рекомендуемо)
1. PR-1: шаги 0-2.
2. PR-2: шаг 3.
3. PR-3: шаг 4.
4. PR-4: шаг 5.
5. PR-5: шаг 6.
6. PR-6: шаг 7.
7. PR-7: шаг 8.
8. PR-8: шаги 9-10.

Каждый PR должен проходить `compileJava + test` и включать обновление архитектурных правил/документации.

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| Циклические зависимости при переносе `runtime` | high | high | Мигрировать `runtime` последним; заранее стабилизировать `application.shared` порты |
| Регрессии HTTP-контрактов при переносе контроллеров | medium | high | API smoke-тест до начала и после каждого PR; единый `GlobalExceptionHandler` |
| Ошибки в транзакционных границах application service | medium | high | Явно фиксировать `@Transactional` на application service (включая `REQUIRES_NEW`), покрыть integration-тестами с БД |
| Неконтролируемый разъезд импортов при массовом Move | medium | medium | Делать перенос пакетами через IDE Refactor + обязательный ArchUnit |
| Долгий конфликтный PR по runtime | high | medium | Разбить runtime на use case-подпакеты и отдельные PR-срезы |
| Случайное смешение Web DTO и application моделей | medium | medium | Ввести `*WebMapper` и lint/ревью правило “контроллер не знает persistence” |

## Критические точки
- Стабилизация `application.shared` на ранней стадии (иначе блокируется весь перенос).
- Миграция `runtime` (максимум связей и побочных эффектов).
- Перенос `platform` в `bootstrap` (риск сломать startup/security цепочку).
- Финальная фаза удаления старых пакетов (нужен полный “зелёный” test suite).

## Итоговые критерии готовности
- [ ] Пакетная структура соответствует целевой (`domain/application/adapters/bootstrap`).
- [ ] `domain` не имеет импортов `org.springframework..` и `com.fasterxml..`.
- [ ] `application` не зависит от `jakarta.persistence..`, `org.springframework.web..`, `..adapters..`.
- [ ] Контроллеры не зависят напрямую от `adapters.persistence`.
- [ ] Транзакционные границы определены на уровне `application service` и покрыты тестами.
- [ ] `./gradlew clean test` в `backend` проходит полностью.
- [ ] `./gradlew build` в `backend` проходит полностью.
- [ ] Все 14 контроллеров переведены в `adapters.rest` с `GlobalExceptionHandler`.
- [ ] Отдельные `*Entity`/`*EntityMapper` не введены (domain class = JPA entity).
- [ ] Все API и тесты переведены на единый формат `ApiResponse<T>/ApiError` (исключение: `204 No Content` без body).
- [ ] Функциональность `idempotency` и `dashboard` сохранена в целевой структуре.
