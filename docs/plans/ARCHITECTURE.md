# Архитектурные правила бэкенда — HGD SDLC

Документ описывает обязательные правила Clean Architecture для этого проекта.  
Нарушения фиксируются на code review и в ArchUnit-тестах.

---

## Целевая структура пакетов

```
ru.hgd.sdlc.
  domain/
    auth/
    workflow/
    execution/
    project/
    catalog/        ← rule + skill
    benchmark/
    publication/
    settings/
    shared/         ← только сквозные доменные абстракции
  application/
    auth/
    workflow/
      find/ create/ archive/ …
    execution/
      start/ approve/ rework/ input/ …
    project/
    catalog/
    benchmark/
    publication/
    settings/
    shared/         ← IdentityPort, ClockPort, WorkspacePort, ProcessExecutionPort
  adapters/
    rest/           ← все контроллеры, DTO, web-маппинг, GlobalExceptionHandler
    persistence/    ← JPA entity, Spring Data репозитории, persistence-маппинг
    plugin/         ← CodingAgentStrategy, NodeExecutor реализации
  bootstrap/        ← @SpringBootApplication, конфигурация, DI wiring
```

Миграции БД живут в отдельном каталоге `backend/src/main/resources/db/` — Java-кода там нет.

---

## Правило зависимостей

```
domain
  ↑
application          (знает domain, не знает адаптеры)
  ↑
adapters/rest        (знает application)
adapters/persistence (знает application + domain)
adapters/plugin      (знает application + domain)
  ↑
bootstrap            (знает все)
```

Нарушение: любой import в обратном направлении.

---
dex

### `domain`

**Разрешено**
- Java-классы, record, enum, sealed interface
- Методы с бизнес-логикой и инвариантами
- Доменные исключения (extends RuntimeException)
- `import jakarta.persistence.*` — аннотации маппинга (`@Entity`, `@Table`, `@Column`, `@Id`, `@OneToMany` и т.д.)

**Запрещено**
- `import org.springframework.*`
- `import com.fasterxml.jackson.*`
- `import ru.hgd.sdlc.application.*` или `adapters.*`
- `@Transactional` (ни Jakarta-, ни Spring-вариант) — транзакции задаются в `adapters/persistence`
- Пакеты-срезы `domain/model/`, `domain/enums/`, `domain/service/` — только домен-пакеты

**Следствие**: доменный класс является одновременно JPA entity.
Отдельные `*Entity`-классы и `*EntityMapper` не нужны.

**Соглашение по именованию**
- Доменная сущность: `PascalCase` (Workflow, Run, Gate)
- Value object: `PascalCase` (WorkflowId, RunStatus)
- Доменное исключение: `*Exception` рядом со своим доменом

---

### `application`

**Разрешено**
- Use case интерфейсы (`*UseCase`)
- Реализации use case (`*Service` / `*Interactor`)
- Command / Query / Result record-классы
- Port-интерфейсы: `*Repository`, `*Gateway`, `*Port`

**Запрещено**
- `import jakarta.persistence.*`
- `import org.springframework.web.*`
- `import org.springframework.transaction.annotation.Transactional` в use case классах
- Web DTO в параметрах/возвращаемых типах
- JPA entity в параметрах/возвращаемых типах
- `Map<String, Object>` как публичный контракт метода

**Именование**
```
FindFlowUseCase           ← интерфейс
FindFlowService           ← реализация
FindFlowQuery             ← входная модель (query)
CreateRunCommand          ← входная модель (command)
RunResult                 ← результат
FlowRepository            ← порт хранения
ProcessExecutionPort      ← порт интеграции
```

---

### `adapters/rest`

**Разрешено**
- `@RestController`, `@RequestMapping`, HTTP-маппинг аннотации
- Web DTO: `*Request`, `*Response`, `*Dto`
- Web-маппинг: `*WebMapper`
- `GlobalExceptionHandler` (`@RestControllerAdvice`)
- `@ExceptionHandler` только в `GlobalExceptionHandler`, не в каждом контроллере

**Запрещено**
- Прямые вызовы репозиториев (обход application)
- Бизнес-логика в контроллерах
- JPA entity в возвращаемых типах
- Возврат доменных объектов напрямую без маппинга

**Envelope**
Все ответы оборачиваются в `ApiResponse<T>`:
```java
record ApiResponse<T>(T data, String errorCode, String message) {}
```

**Ошибки** — машинный код из enum:
```
WORKFLOW_NOT_FOUND, VALIDATION_ERROR, GATE_NOT_FOUND, …
```

---

### `adapters/persistence`

**Разрешено**
- `JpaRepository` расширения
- `@Transactional` — только здесь или в реализации порта
- JPQL / native queries, `@Query`
- `@Repository`

**Запрещено**
- HTTP-логика
- Бизнес-сценарии

**Именование**
```
WorkflowJpaRepository     ← Spring Data интерфейс (работает с доменным классом Workflow)
WorkflowRepositoryImpl    ← реализует WorkflowRepository из application
```

Отдельных `WorkflowEntity` и `WorkflowEntityMapper` нет — доменный класс сам несёт JPA-аннотации.

---

### `adapters/plugin`

Адаптеры внешних исполнителей: CodingAgent стратегии, NodeExecutor реализации.

**Разрешено**
- Реализация портов из `application`
- Адаптация форматов внешней системы
- Обработка ошибок интеграции

**Запрещено**
- `@RestController`
- JPA
- Оркестрация use case

---

### `bootstrap`

**Разрешено**
- `@SpringBootApplication`
- `@Configuration`, `@Bean`
- Security config, CORS config
- Scheduler config
- DI wiring адаптеров с портами

**Запрещено**
- Новая бизнес-логика
- Реализации use case поверх существующих

---

## Типобезопасность на границах слоёв

| Запрещено                                              | Вместо этого                          |
|--------------------------------------------------------|---------------------------------------|
| `Map<String, Object>` как публичный контракт           | типизированный record                 |
| `String` для конечного набора значений                 | enum или value object                 |
| Строковые ключи как межслойный протокол                | общий тип из `domain` или `application` |
| Несколько вариантов без exhaustive match               | `sealed interface` + record реализации |

---

## Транзакционные границы

- `@Transactional` не используется в `domain` и `application`
- Транзакции задаются в `adapters/persistence` в реализации порта
- Граница транзакции = граница атомарного бизнес-сценария, не техническая операция

---

## ArchUnit — что тестировать

```java
// domain не зависит от spring-framework и jackson (JPA разрешён)
noClasses().that().resideInAPackage("..domain..")
    .should().dependOnClassesThat()
    .resideInAnyPackage("org.springframework..", "com.fasterxml..");

// application не зависит от адаптеров
noClasses().that().resideInAPackage("..application..")
    .should().dependOnClassesThat()
    .resideInAnyPackage("..adapters..");

// application не использует Jakarta Persistence напрямую
noClasses().that().resideInAPackage("..application..")
    .should().dependOnClassesThat()
    .resideInAPackage("jakarta.persistence..");

// контроллеры не вызывают репозитории напрямую
noClasses().that().areAnnotatedWith(RestController.class)
    .should().dependOnClassesThat()
    .resideInAPackage("..adapters.persistence..");
```

---

## Быстрая шпаргалка

```
Где живёт X?
─────────────────────────────────────────────────────
Run (@Entity), RunStatus, Gate  → domain/execution/
StartRunUseCase, StartRunCommand → application/execution/start/
RunJpaRepository, RunRepositoryImpl → adapters/persistence/
RuntimeController, RunResponse  → adapters/rest/
ClaudeCodingAgentStrategy       → adapters/plugin/
@SpringBootApplication          → bootstrap/
```

Отдельного `RunEntity` нет — `Run` в domain сам несёт `@Entity`.
