# Test Plan

Актуально на: 2026-05-07

## Статус покрытия

~8.7% по числу файлов (355 prod / 31+6 test). Сильное покрытие runtime/execution; значительные пробелы в persistence, catalog, publication и REST-слое.

---

## Реализовано (P1-пятёрка)

| Тест-класс | Тестов | Что покрыто |
|---|---|---|
| `catalog/FlowYamlParserTest` | 11 | null/blank YAML; синтаксическая ошибка; missing required field; unknown node type; корректный парсинг terminal/command/human_approval; числовая version → string; rule_refs → пустой список |
| `runtime/application/RunStepServiceTest` | 5 | Ранний выход при не-RUNNING статусе; остановка цикла при false от executor; overflow после 128 итераций → failRun("RUNTIME_TICK_OVERFLOW"); кастомный лимит |
| `application/publication/PublicationServiceTest` | 10 | Отказ без роли TECH_APPROVER; self-approval; approve не-PENDING; NotFoundException; reject → REJECTED + lastError; retry на не-FAILED; upsert создаёт/обновляет; listRequests с фильтром и без |
| `runtime/CommandNodeExecutorTest` | 3 | nodeKind()="command"; делегирует executeCommandNode(); возвращает false при false от stepService |
| `runtime/HumanApprovalNodeExecutorTest` | 3 | nodeKind()="human_approval"; вызывает skipOrOpenGate(HUMAN_APPROVAL, AWAITING_DECISION); true при skip (debug) |
| `runtime/RuntimeControllerTest` | 9 | 401 без токена (GET runs, GET run, POST approve); 404 на несуществующий run; 201 при создании run; 400 без Idempotency-Key; cancel run на gate; список runs; gate inbox |
| `runtime/HumanInputNodeExecutorTest` | 3 | nodeKind()="human_input"; вызывает skipOrOpenGate(HUMAN_INPUT, AWAITING_INPUT); true при skip (debug) |
| `runtime/application/RunLifecycleServiceTest` | 5 | flow not found → NotFoundException; дубликат активного run → ConflictException; cancel делегирует в runtimeStepTxService; retry не-FAILED → ConflictException; WAITING_PUBLISH → dispatchPublish |
| `catalog/FlowServiceTest` | 2 | пустой flowYaml → ValidationException; listLatest предпочитает PUBLISHED над DRAFT |
| `catalog/RuleServiceTest` | 1 | resource_version mismatch при существующем draft → ConflictException |
| `catalog/SkillServiceTest` | 1 | requestDeprecation для не-ACTIVE lifecycle → ValidationException |

---

## Осталось

### P1 — Критично

#### REST-контроллеры без тестов

| Контроллер | Ключевые сценарии |
|---|---|
| `FlowController` | list flows, get by id, create/update/publish flow, 404 на missing |
| `BenchmarkController` | start benchmark run, list cases, list runs |
| `RuleTemplateController` | generate template, validate rule YAML |
| `SkillTemplateController` | generate template, validate skill YAML |
| `UserManagementController` | create user, change role, disable user, 409 при дубликате username |
| `OverviewController` | GET /api/overview возвращает правильную структуру |

Паттерн: `@SpringBootTest` + `@AutoConfigureMockMvc` + `@ActiveProfiles("test")`, аутентификация через `POST /api/auth/login`.

#### Publication git pipeline

`PublicationServiceTest` покрывает только validation до git. Нужно добавить:
- `approveSkillPublication` happy path — мок ProcessBuilder (или `@TempDir` с реальным bare-repo), проверка commit SHA в ответе
- `retrySkillPublication` для FAILED-запроса
- team-scope публикация — git не вызывается, статус сразу PUBLISHED

---

### P2 — Реализовано ✓

#### `RunLifecycleService` (unit, Mockito)

Зависимости для мока: `RuntimeStepTxService`, `ExecutionRunRepository`, `ExecutionGateInstanceRepository`, `SettingsService`, `WorkspacePort`, `ProcessExecutionPort`.

| Тест | Сценарий |
|---|---|
| `createRunValidatesFlowExists` | flow не найден → NotFoundException |
| `createRunValidatesNoDuplicateActiveRun` | уже есть активный run на ветке → ConflictException |
| `cancelRunTransitionsToCancelled` | run в RUNNING → статус RUNNING (мечет cancel-флаг), async cancellation |
| `resumeRunRequiresWaitingStatus` | run не в WAITING_GATE → ValidationException |
| `retryRunRequiresFailedStatus` | run не в FAILED → ConflictException |

#### `HumanInputNodeExecutor` (unit, Mockito) ✓

Аналогично `HumanApprovalNodeExecutorTest`, но:
- `nodeKind()` = "human_input"
- вызывает `skipOrOpenGate(HUMAN_INPUT, AWAITING_INPUT)`
- при skip создаёт output файлы (`on_submit` переход)

#### `FlowService` / `RuleService` / `SkillService` lifecycle (unit, Mockito) ✓

| Тест | Сценарий |
|---|---|
| `publishFlowRejectsDraftWithoutContent` | пустой YAML → ValidationException |
| `publishRuleValidatesVersion` | версия уже существует → ConflictException |
| `deprecateSkillSetsLifecycleStatus` | ACTIVE → DEPRECATED |
| `listPublishedFlowsFiltersByStatus` | только PUBLISHED возвращаются |

---

### P3 — Желательно

#### Shared utilities (pure unit, без Spring)

| Класс | Тест-сценарии |
|---|---|
| `JsonSchemaValidator` | validate корректного JSON; validate с ошибкой → ValidationException; missing schema file → IllegalStateException |
| `SemverUtil` | корректный semver парсится; невалидный → exception; сравнение версий |
| `ChecksumUtil` | SHA-256 детерминирован; разный контент → разный checksum |
| `MarkdownFrontmatterParser` | frontmatter извлекается корректно; файл без frontmatter; невалидный YAML в frontmatter |

#### `CatalogValidationService` (unit, Mockito)

- rule с пустым `instruction` → ValidationException
- skill с недопустимым `scope` → ValidationException
- flow с циклом в графе → ValidationException (если проверяется)

#### `UserManagementService` (unit, Mockito)

- createUser с существующим username → ConflictException
- changeRole на несуществующего пользователя → NotFoundException
- disableUser последнего ADMIN → ValidationException

---

### P4 — Низкий приоритет

| Класс | Комментарий |
|---|---|
| `OverviewService` | Агрегация — тестируется через `/api/overview` контракт |
| `IdempotencyService` | Логика дедупликации; ключ уже использован → возврат кешированного ответа |
| `HealthController` | GET /api/health → 200 (почти бесплатный тест) |
| Persistence adapters | Покрываются интеграционными тестами через реальную H2 |

---

## Конвенции

**Unit-тест (без Spring):**
```java
class FooServiceTest {
    private BarRepository repo = Mockito.mock(BarRepository.class);
    private FooService service = new FooService(repo);

    @Test
    void scenarioName() { ... }
}
```

**Интеграционный тест (REST):**
```java
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)  // если нужен runtime
class FooControllerTest extends RuntimeIntegrationTestBase {
    // или без extends, если не нужен git/workspace setup
}
```

**Тестовый пользователь:** `test / test` (роль `FLOW_CONFIGURATOR`)  
**Java:** `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`  
**Один тест:** `./gradlew test --tests "ru.hgd.sdlc.catalog.FlowYamlParserTest"`
