# План реализации: трансформация backend в Clean Architecture (один Gradle-модуль)

## Краткое резюме
Цель: перевести `backend` на структуру `domain / application / adapters / bootstrap` без разделения на отдельные Gradle-модули и без изменения внешнего HTTP-контракта.  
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
- **Решение 3: `application` не содержит framework-зависимостей**  
  Use case слои остаются framework-agnostic; Spring/JPA/Web допустимы только в `adapters` и `bootstrap`.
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
│  ├─ project
│  ├─ benchmark
│  ├─ publication
│  ├─ settings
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
│  ├─ project
│  ├─ benchmark
│  ├─ publication
│  ├─ settings
│  └─ shared
├─ adapters
│  ├─ rest
│  ├─ persistence
│  └─ plugin
└─ bootstrap
```

## Правила зависимостей (обязательные)
1. `domain` не зависит от Spring/Web/Jackson.
2. `application` зависит только от `domain` и своих портов (без JPA/Web/adapters).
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
- Зафиксировать “контракт” ответов существующих API (минимум: status + shape body).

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
  - транзакции (`@Transactional`) только здесь.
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

### Шаг 6 — Волна medium-risk доменов: workflow + publication + benchmark (сложность: high)
**Цель**: завершить миграцию доменов, на которые опирается execution/runtime.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/flow/**`
- `backend/src/main/java/ru/hgd/sdlc/publication/**`
- `backend/src/main/java/ru/hgd/sdlc/benchmark/**`

**Детали реализации**:
- `flow` -> `domain.workflow` + `application.workflow`:
  - `SaveFlowUseCase`, `FindFlowUseCase`, `ListFlowsUseCase`, `ArchiveFlowUseCase`.
- Публикацию и бенчмарки перевести в аналогичный шаблон use case + repository port + adapter impl.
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

### Шаг 8 — adapters/persistence: завершение транзакционных границ и репозиториев (сложность: medium)
**Цель**: привести все репозитории и транзакции к единому паттерну adapter-слоя.

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/**`
- Use case реализации в `application/**` (удаление `@Transactional`).

**Детали реализации**:
- На каждый `application.*Repository` порт:
  - `*JpaRepository` (Spring Data interface).
  - `*RepositoryImpl` (`@Repository`, `@Transactional`) как bridge.
- Удалить `@Transactional` и persistence imports из use case классов.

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
| Потеря транзакционности после удаления `@Transactional` из use case | medium | high | Перенос транзакций только в `adapters.persistence`, integration-тесты с БД |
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
- [ ] Все `@Transactional` убраны из use case и находятся в persistence-адаптерах.
- [ ] `./gradlew clean test` в `backend` проходит полностью.
- [ ] `./gradlew build` в `backend` проходит полностью.
- [ ] Все 14 контроллеров переведены в `adapters.rest` с `GlobalExceptionHandler`.
- [ ] Отдельные `*Entity`/`*EntityMapper` не введены (domain class = JPA entity).

