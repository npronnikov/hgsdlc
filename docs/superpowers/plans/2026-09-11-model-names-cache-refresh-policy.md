# ModelNamesCache Refresh Policy Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Prevent a missing requested model from starting two ACP probes against a fresh catalog, while allowing one rate-limited refresh when the cached catalog or the previous refresh attempt is old enough.

**Architecture:** Keep the process-local cache inside `AcpCodingAgentModelCatalogAdapter`. Rename the map to `modelNamesCache`, extend each cached entry with successful-load and last-refresh-attempt timestamps, and let the adapter decide whether a missing-model refresh is due before starting ACP.

**Tech Stack:** Java 21, Spring Boot 3.3 duration properties, monotonic `LongSupplier` clock, JUnit 5, Mockito, Gradle.

---

## Краткое резюме

Изменение состоит из трёх атомарных задач: расширение встроенного кэша и ACP-адаптера, замена unconditional refresh в model resolution и итоговая верификация. Новый cache-класс или Spring bean не создаются.

## Архитектурные решения

- **Кэш остаётся в ACP-адаптере:** `AcpCodingAgentModelCatalogAdapter` сохраняет `cacheLock`, generation protection и single-flight probes.
- **Имя `modelNamesCache`:** текущая map `cachedCatalogs` переименовывается в `modelNamesCache`; одна запись называется `CachedModels`.
- **TTL и refresh cooldown не смешиваются:** `ttl=24h` определяет срок жизни записи; `refresh-on-miss-min-age=1h` ограничивает частоту ACP refresh при отсутствующей модели.
- **Возраст refresh:** считается от `max(loadedAtNanos, lastRefreshAttemptAtNanos)`. Успешная загрузка обновляет оба времени; неудачная попытка — только `lastRefreshAttemptAtNanos`.
- **Refresh не инвалидирует entry заранее:** при ACP-ошибке сохраняются старый каталог и cooldown. Явная `invalidateModels()` по runtime/settings по-прежнему удаляет entry немедленно.
- **Порт возвращает optional refresh result:** `Optional.empty()` означает, что refresh ещё не разрешён; present содержит результат выполненного ACP refresh, включая пустой список.

## Карта файлов

- Modify `backend/src/main/resources/application.yml` — add `runtime.model-names-cache.ttl: 24h` and `refresh-on-miss-min-age: 1h`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentModelCatalogPort.java` — add optional `refreshModelsIfDue` contract.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java` — retain and extend the embedded cache, inject durations with `@Value`, and implement age-qualified refresh.
- Modify `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapterTest.java` — cover timestamps, boundaries, cooldown, failures and concurrency.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java` — use optional refresh instead of invalidation plus second load.
- Modify `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionServiceTest.java` — cover cold/recent and aged catalog paths.
- Modify `docs/superpowers/specs/2026-09-10-coding-agent-model-catalog-cache-design.md` — document the revised policy and `modelNamesCache` terminology.

No new production class, database migration, REST DTO, controller, frontend or API response change is required.

---

## Шаги реализации

### Шаг 1 — Расширить встроенный cache и ACP-адаптер (high)

**Цель:** добавить к текущей cache entry время успешной загрузки и последней refresh-попытки, не вынося cache state из адаптера.

**Файлы:**

- Modify `backend/src/main/resources/application.yml`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentModelCatalogPort.java`.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java`.
- Test `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapterTest.java`.

**Зависит от:** нет зависимостей.

- [ ] **Шаг 1.1: Написать failing adapter tests**

Add deterministic tests with the existing `AtomicLong ticker` constructor seam:

```java
@Test void doesNotRefreshCatalogYoungerThanConfiguredMinimumAge();
@Test void refreshesCatalogAtConfiguredMinimumAgeBoundary();
@Test void successfulRefreshResetsLoadedAt();
@Test void failedRefreshRetainsCatalogAndStartsCooldown();
@Test void emptyRefreshRetainsCatalogAndStartsCooldown();
@Test void concurrentDueRefreshRequestsStartAtMostOneAcpProbe();
@Test void explicitInvalidationDuringRefreshPreventsStaleRepopulation();
```

The P2 regression assertion must demonstrate exactly one process start:

```java
adapter.loadModels("codex");
Optional<List<AcpModelInfo>> refreshed = adapter.refreshModelsIfDue("codex");

assertTrue(refreshed.isEmpty());
Mockito.verify(launcher, Mockito.times(1)).start(
        Mockito.anyString(), Mockito.any(), Mockito.any(UUID.class),
        Mockito.eq(List.of()), Mockito.eq(Map.of()), Mockito.any(Duration.class));
```

At the one-hour boundary, the second probe must be allowed and reset the timestamp:

```java
adapter.loadModels("codex");
ticker.addAndGet(Duration.ofHours(1).toNanos());
assertEquals("model-b", adapter.refreshModelsIfDue("codex")
        .orElseThrow().getFirst().modelId());
assertTrue(adapter.refreshModelsIfDue("codex").isEmpty());
```

- [ ] **Шаг 1.2: Запустить RED-тесты**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapterTest"
```

Expected: compilation/test failure because `refreshModelsIfDue` and timestamp/cooldown behavior do not exist.

- [ ] **Шаг 1.3: Добавить YAML и port contract**

Add under `runtime:`:

```yaml
  model-names-cache:
    ttl: 24h
    refresh-on-miss-min-age: 1h
```

Extend the port without breaking the stub adapter:

```java
public interface CodingAgentModelCatalogPort {
    List<AcpModelInfo> loadModels(String codingAgent);

    default Optional<List<AcpModelInfo>> refreshModelsIfDue(String codingAgent) {
        return Optional.empty();
    }

    default void invalidateModels(String codingAgent) {}
    default void invalidateAllModels() {}
}
```

- [ ] **Шаг 1.4: Расширить cache entry на месте**

Replace the current two-field entry and map with:

```java
private record CachedModels(
        List<AcpModelInfo> models,
        long loadedAtNanos,
        long expiresAtNanos,
        long lastRefreshAttemptAtNanos
) {
    private CachedModels {
        models = List.copyOf(models);
    }

    CachedModels withRefreshAttempt(long attemptedAtNanos) {
        return new CachedModels(models, loadedAtNanos, expiresAtNanos, attemptedAtNanos);
    }
}

private final Map<String, CachedModels> modelNamesCache = new HashMap<>();
private final long modelCacheTtlNanos;
private final long refreshOnMissMinAgeNanos;
```

Inject both durations in the production constructor while preserving explicit package-private test constructors:

```java
public AcpCodingAgentModelCatalogAdapter(
        AcpProcessLauncher launcher,
        AcpProcessManager processManager,
        RunWorkspaceBootstrap workspaceBootstrap,
        @Value("${runtime.model-names-cache.ttl:24h}") Duration modelCacheTtl,
        @Value("${runtime.model-names-cache.refresh-on-miss-min-age:1h}") Duration refreshMinAge
) { /* delegate to existing test seam */ }
```

Validate `modelCacheTtl` as positive and `refreshMinAge` as non-negative in the constructor. Do not require `refreshMinAge < ttl`: a value greater than or equal to TTL intentionally disables refresh-on-miss before normal expiry.

- [ ] **Шаг 1.5: Добавить atomic refresh reservation**

Inside `synchronized (cacheLock)`, `reserveRefreshIfDue(key)` must:

1. Read and TTL-check `modelNamesCache.get(key)`.
2. Return no permit when no live entry exists.
3. Compare `now` with `max(loadedAtNanos, lastRefreshAttemptAtNanos)` using subtraction, not wall-clock time.
4. Before releasing the lock, replace the entry with `entry.withRefreshAttempt(now)`.
5. Return the current invalidation generation as the probe token.

The result can remain a private record in the adapter:

```java
private record RefreshPermit(String key, long generation) {}
```

- [ ] **Шаг 1.6: Выполнить refresh через текущий single-flight path**

```java
@Override
public Optional<List<AcpModelInfo>> refreshModelsIfDue(String codingAgent) {
    String key = TextUtil.normalize(codingAgent);
    RefreshPermit permit = reserveRefreshIfDue(key);
    if (permit == null) {
        return Optional.empty();
    }
    return Optional.of(probeShared(codingAgent, key, permit.generation()));
}
```

Refactor the current `inFlightProbes` block into a shared probe path with an explicit mode, for example `probeShared(codingAgent, key, generation, ProbeMode mode)`. Both ordinary cold loads and refreshes use the same future, so one normalized agent has at most one live ACP probe. `READ_THROUGH` performs the current second cache check after winning `putIfAbsent`; `FORCE_REFRESH` deliberately skips that check, otherwise it would return the old entry without contacting ACP. Preserve process-slot behavior, cleanup and exception translation.

On a successful non-empty probe, replace the entry and set all timestamps from the same `ticker.getAsLong()` value:

```java
long loadedAt = ticker.getAsLong();
modelNamesCache.put(key, new CachedModels(
        models,
        loadedAt,
        loadedAt + modelCacheTtlNanos,
        loadedAt));
```

Do not replace an existing entry with an empty result. On exception, leave the entry containing the already-recorded `lastRefreshAttemptAtNanos`; this enforces cooldown after failure.

- [ ] **Шаг 1.7: Сохранить explicit invalidation semantics**

Update existing `invalidateModels`, `invalidateAllModels` and cache helpers to use `modelNamesCache`. Preserve generation increments and removal from `inFlightProbes`, so runtime/settings invalidation ignores refresh cooldown and stale probes cannot repopulate the cache.

- [ ] **Шаг 1.8: Запустить GREEN-тесты**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapterTest"
cd backend && ./gradlew compileJava
```

Expected: all existing and new adapter tests PASS; compilation succeeds.

- [ ] **Шаг 1.9: Коммит**

```bash
git add backend/src/main/resources/application.yml backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentModelCatalogPort.java backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapterTest.java
git commit -m "feat(runtime): rate limit model names refresh"
```

---

### Шаг 2 — Заменить unconditional refresh в model resolution (medium)

**Цель:** повторять pure resolution только когда адаптер разрешил и реально выполнил refresh.

**Файлы:**

- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java:65-79`.
- Test `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionServiceTest.java:92-124`.

**Зависит от:** шаг 1.

- [ ] **Шаг 2.1: Заменить старый тест тремя failing-сценариями**

```java
@Test void doesNotReloadWhenMissingModelCatalogIsNotDueForRefresh();
@Test void resolvesAgainstRefreshedCatalogWhenRefreshIsDue();
@Test void rejectsAfterOneDueRefreshWhenModelRemainsMissing();
```

The cold/recent path verifies:

```java
Mockito.when(catalogPort.loadModels("codex"))
        .thenReturn(List.of(new AcpModelInfo("model-a", "Model A", null)));
Mockito.when(catalogPort.refreshModelsIfDue("codex"))
        .thenReturn(Optional.empty());

RunModelException exception = assertThrows(RunModelException.class,
        () -> service.resolve(emptyFlow(), "codex", "model-b", false));

assertEquals("RUN_MODEL_UNAVAILABLE", exception.getErrorCode());
Mockito.verify(catalogPort, Mockito.times(1)).loadModels("codex");
Mockito.verify(catalogPort, Mockito.never()).invalidateModels("codex");
```

The aged path stubs `refreshModelsIfDue("codex")` with `Optional.of(...)` and verifies exactly one refresh call and no second `loadModels` call.

- [ ] **Шаг 2.2: Запустить RED-тесты**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunModelResolutionServiceTest"
```

Expected: fresh-catalog scenario observes current invalidation and second `loadModels()`.

- [ ] **Шаг 2.3: Внести минимальное service-изменение**

```java
public RunModelResolution resolve(
        FlowModel flow,
        String codingAgent,
        String requestedModel,
        boolean explicitConfirmation
) {
    try {
        return resolve(flow, loadModels(codingAgent), requestedModel, explicitConfirmation);
    } catch (RunModelException ex) {
        if (!"RUN_MODEL_UNAVAILABLE".equals(ex.getErrorCode())) {
            throw ex;
        }
        return catalogPort.refreshModelsIfDue(codingAgent)
                .map(models -> resolve(flow, models, requestedModel, explicitConfirmation))
                .orElseThrow(() -> ex);
    }
}
```

Do not add a loop and do not invalidate from this method. Public invalidation remains for runtime `RUN_MODEL_UNAVAILABLE` and settings events.

- [ ] **Шаг 2.4: Запустить GREEN-тесты**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunModelResolutionServiceTest" --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest"
```

Expected: tests PASS; runtime rejection still explicitly invalidates and does not retry an AI node.

- [ ] **Шаг 2.5: Коммит**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionServiceTest.java
git commit -m "fix(runtime): avoid duplicate fresh model probe"
```

---

### Шаг 3 — Обновить спецификацию и верифицировать backend (low)

**Цель:** синхронизировать исходную cache-спецификацию с новой политикой и проверить регрессии.

**Файлы:**

- Modify `docs/superpowers/specs/2026-09-10-coding-agent-model-catalog-cache-design.md`.
- Verify all files listed above.

**Зависит от:** шаги 1–2.

- [ ] **Шаг 3.1: Обновить documentation semantics**

Document these exact rules:

```text
- The map remains inside AcpCodingAgentModelCatalogAdapter and is named modelNamesCache.
- Successful non-empty loads set loadedAt and lastRefreshAttemptAt to now.
- A model miss can refresh only after refresh-on-miss-min-age.
- Refresh reservation records lastRefreshAttemptAt before ACP starts.
- Failed and empty refreshes retain the previous entry and cooldown.
- Explicit invalidation removes the entry regardless of age.
- A cold or TTL-expired successful load is not immediately retried.
```

- [ ] **Шаг 3.2: Запустить целевые тесты**

```bash
cd backend && ./gradlew test \
  --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapterTest" \
  --tests "ru.hgd.sdlc.application.execution.service.RunModelResolutionServiceTest" \
  --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest"
```

Expected: BUILD SUCCESSFUL, zero failed tests.

- [ ] **Шаг 3.3: Запустить полную backend-проверку**

```bash
cd backend && ./gradlew test
cd backend && ./gradlew build
```

Expected: both commands finish with `BUILD SUCCESSFUL` and no test failures.

- [ ] **Шаг 3.4: Проверить diff и коммит**

```bash
git diff --check
git status --short
git add docs/superpowers/specs/2026-09-10-coding-agent-model-catalog-cache-design.md
git commit -m "docs(runtime): document model names cache refresh"
```

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|---|---|---|---|
| Два concurrent model-miss запускают два ACP refresh | medium | high | Записывать refresh attempt под `cacheLock` до probe и использовать общий `inFlightProbes`. |
| Неудачный refresh повторяется на каждый запрос | high без cooldown | high | Не удалять entry до refresh; записывать `lastRefreshAttemptAtNanos` до ACP. |
| Старый in-flight probe публикует cache после invalidation | low | high | Сохранить generation token и тест invalidation-during-probe. |
| Перевод системных часов ломает возраст | low | medium | Оставить `System.nanoTime()`/`LongSupplier`, не использовать `Instant.now()`. |
| Ошибочные duration-значения дают tight loop или бесконечный cache | low | high | Constructor fail-fast: positive TTL and non-negative refresh minimum age. |

## Критические точки

- `lastRefreshAttemptAtNanos` обновляется **до** ACP-probe под тем же `cacheLock`.
- Age-qualified refresh не вызывает `invalidateModels()` и не теряет cooldown при ошибке.
- Пустой refresh не затирает ранее успешный непустой каталог.
- Явная invalidation по runtime-ошибке или settings event не подчиняется cooldown.
- Если `refresh-on-miss-min-age >= ttl`, refresh-on-miss фактически отключён до normal expiry; это допустимая конфигурация.

## Итоговые критерии готовности

- [ ] Кэш остаётся внутри `AcpCodingAgentModelCatalogAdapter`; новый production cache-класс не создаётся.
- [ ] Холодный запрос с недоступной `requestedModel` запускает ровно один ACP probe.
- [ ] Повторный model miss в течение `refresh-on-miss-min-age` не запускает ACP.
- [ ] Model miss после достижения порога запускает не более одного shared ACP refresh.
- [ ] Успешный непустой refresh заменяет каталог и сбрасывает его возраст в 0.
- [ ] Ошибка или пустой age-qualified refresh сохраняет старый каталог и cooldown до его обычного TTL-истечения.
- [ ] Explicit per-agent/all invalidation и settings invalidation сохраняют текущее поведение.
- [ ] API response shapes и frontend не изменяются.
- [ ] `cd backend && ./gradlew test` — all tests pass.
- [ ] `cd backend && ./gradlew build` — build succeeds without new warnings.
