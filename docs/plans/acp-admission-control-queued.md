# План: admission control для ACP + QUEUED

Только внутренний потолок процессов (`ACP_PROCESS_LIMIT_REACHED` → `QUEUED` + шедулер)
плюс короткий idle-таймаут гейт-процессов. Rate-limit самого агента (Claude 5h / Codex
quota) в этой итерации **не** трогаем.

## Итоговое поведение
- AI-нода при исчерпании потолка не падает — run уходит в `QUEUED (reason=acp_capacity)`,
  цикл `processRunStep` останавливается.
- Шедулер раз в N секунд берёт старейшие `QUEUED` и, пока есть свободные слоты, возобновляет
  их (`RUNNING` → `dispatchProcessRunStep`), не больше `cap − liveCount` за тик.
- Освобождение слота (`stop`/`suspendIdle`) будит шедулер немедленно (event), не дожидаясь тика.
- Gate chat при потолке возвращает `503 capacity_unavailable` + стрим-событие `capacity`,
  **не** пишет agent-message и **не** плодит дубли user-message.
- Гейт-процессы гасятся через отдельный короткий idle-таймаут
  (`acp_gate_idle_timeout_seconds`, дефолт 180с).

---

## Фаза 1. Домен и схема

**1.1 `RunStatus.QUEUED`** — `RunStatus.java`. Добавить значение (после `RUNNING`).

**1.2 Поля на `RunEntity`**: `queued_reason` (String, nullable), `queued_at` (Instant, nullable).
Добавить в сущность + билдер + геттеры/сеттеры.

**1.3 Миграция** `053-run-queued-capacity.sql` (перепроверить текущий максимум номера) и
зарегистрировать в `db.changelog-master.yaml`:
```sql
--liquibase formatted sql
--changeset hgd:053-run-queued-capacity
ALTER TABLE run ADD COLUMN queued_reason VARCHAR(64);
ALTER TABLE run ADD COLUMN queued_at TIMESTAMP;
```
Hibernate в режиме `validate` — без миграции приложение не стартует.

---

## Фаза 2. Порт ёмкости и LRU в менеджере процессов

**2.1** Расширить `AcpProcessLifecyclePort`:
```java
boolean hasCapacity(UUID runId);   // процесс run'а уже жив ИЛИ liveCount < cap (после LRU-эвикта)
```

**2.2** В `AcpProcessManager`:
- `hasCapacity(runId)` — `synchronized`: `true`, если `processes.get(runId)` жив; иначе
  `liveCount()` после попытки LRU-эвикта.
- **LRU-эвикт (мягкий потолок):** при `liveCount >= cap` найти самый давний по `lastSeenAt`
  процесс со статусом `IDLE`, чей run в `WAITING_GATE`/`HUMAN_TAKEOVER`, и вызвать
  `suspendIdle(runId)`. Активные (`ACTIVE`) и не-гейтовые не трогаем. После эвикта пересчитать
  `liveCount`.
- `ensureRunProcess` оставляет исключение как бэкстоп (гонка между `hasCapacity` и реальным
  резервом).
- **Опционально (угол №4):** резерв слота (placeholder в мапе) под локом, а
  `start()`+`initialize()` вынести из-под `synchronized`. В этой итерации можно не делать —
  отметить как долг.

**2.3 Event освобождения слота.** В `stop()` и `suspendIdle()` после `destroy` публиковать
`ApplicationEventPublisher.publishEvent(new AcpSlotFreedEvent())`. Менеджер уже Spring-bean —
добавить publisher в конструктор.

---

## Фаза 3. Admission в run-step (основной путь)

**3.1** В `RunStepService.executeCurrentNode`, **до** `createNodeExecution`, для AI-ноды:
```java
if (NodeKind.AI.equals(nodeKind) && !acpProcessLifecyclePort.hasCapacity(run.getId())) {
    runStateTxService.markRunQueued(run.getId(), "acp_capacity");
    return false; // выходим из цикла, ноду не создаём — зомби-строк нет
}
```
Здесь ещё нет prompt-package/materialize, поэтому повторная постановка в очередь ничего не тратит.

**3.2** `RunStateTxService.markRunQueued(runId, reason)` — по образцу `markRunStarted`
(`REQUIRES_NEW`): только из `RUNNING`, ставит `QUEUED` + `queued_reason`/`queued_at`, аудит
`RUN_QUEUED` (новый `AuditEvent`). `markRunResumed(runId)`: только из `QUEUED` → `RUNNING`,
чистит `queued_reason`/`queued_at`, аудит `RUN_RESUMED`; возвращает `boolean` успеха перехода
(для гонки двух шедулеров).

---

## Фаза 4. Бэкстоп на гонку (глубокое исключение)

**4.1** Новое исключение `CapacityUnavailableException extends AcpRuntimeException`
(код `ACP_CAPACITY_UNAVAILABLE`) — отдельно от `NodeFailureException`, чтобы run-step отличал
«нет ёмкости» от «нода упала».

**4.2** В `AiNodeExecutionService` `catch (AcpProcessLimitReachedException ex)` заменить: не
`captureAfterAiInvocation` + `NodeFailureException`, а `throw new CapacityUnavailableException(...)`
(turn не стартовал, токенов нет — capture не нужен).

**4.3** В `RunStepService.executeCurrentNode` добавить `catch (CapacityUnavailableException ex)`
**вокруг** `nodeExecutionRouter.execute` (рядом с `catch(NodeFailureException)`):
- пометить только что созданный node execution как `CANCELLED` (reason `capacity_requeue`) —
  безопасно: `loadWorkflowProgress` фильтрует `SUCCEEDED`, `countConsecutiveRetryableFailures`
  считает только `FAILED`, поэтому cancelled-attempt не искажает retry/progress;
- `runStateTxService.markRunQueued(run.getId(), "acp_capacity")`;
- `return false`.

Побочка: cancelled-attempt инкрементит `attempt_no` — косметически, приемлемо.

---

## Фаза 5. Шедулер очереди

**5.1** Новый `AcpCapacityScheduler` (по образцу `AcpProcessSweeper` и `RunScheduleDispatchJob`):
```java
@Scheduled(fixedDelay = 10_000L)  // + @EventListener(AcpSlotFreedEvent) → тот же promote()
void promote() {
    int free = cap - liveCount();
    if (free <= 0) return;
    List<RunEntity> queued = runRepository.findByStatusInOrderByCreatedAtAsc(List.of(RunStatus.QUEUED)); // FIFO, уже есть
    for (RunEntity run : queued) {
        if (free <= 0) break;
        if (runStateTxService.markRunResumed(run.getId())) {   // атомарный QUEUED→RUNNING
            runtimeCommandService.dispatchProcessRunStep(run.getId());
            free--;
        }
    }
}
```
- `findByStatusInOrderByCreatedAtAsc` уже есть в `ExecutionRunRepository`.
- Промоут ≤ `free` — защита от re-queue-шторма.
- `markRunResumed` возвращает false при проигранной гонке (другой шедулер/recovery уже поднял) →
  пропускаем.
- Зависимость на `RuntimeCommandService.dispatchProcessRunStep` (уже есть) — следить за циклом
  бинов, при необходимости `@Lazy`.

---

## Фаза 6. Gate chat при потолке

**6.1** В `GateAskService.executeAsk`:
- **user-message сохранять только после успешного старта turn'а** (перенести `saveUserMessage` —
  либо после первого чанка ответа, либо в `finally` только при не-capacity исходе), иначе retry
  задваивает вопрос.
- `catch (AcpProcessLimitReachedException ex)`: **не** звать `persistAskError`/`saveAgentMessage`.
  Эмитить `GateAskStreamEvent("capacity", {...retry_after})`; при `throwOnError` — пробрасывать
  `CapacityUnavailableException` (или мапить в 503).

**6.2** `GlobalExceptionHandler`: для `CapacityUnavailableException` вернуть
`503 SERVICE_UNAVAILABLE` с кодом `ACP_CAPACITY_UNAVAILABLE` (сейчас
`AcpProcessLimitReachedException` даёт 409 — оставить для обратной совместимости или тоже
перевести на 503; для чата важна именно retriable-семантика).

---

## Фаза 7. Короткий idle-таймаут гейт-процессов

**7.1 Настройка** `acp_gate_idle_timeout_seconds` (дефолт 180):
- ключ в `SettingsService` (`ACP_GATE_IDLE_TIMEOUT_SECONDS_KEY`);
- `DEFAULT_ACP_GATE_IDLE_TIMEOUT_SECONDS=180` + getter в `SystemSettingStore`;
- протянуть через update-command записи в `SettingsService` (там уже идут
  `acpIdleTimeoutSeconds`/`acpMaxLiveProcesses` парой, добавить третий параметр во все record'ы
  и вызовы).

**7.2** В `AcpProcessSweeper`: для `GATE_WAIT_STATUSES` использовать
`getAcpGateIdleTimeoutSeconds()` вместо общего `getAcpIdleTimeoutSeconds()`. `lastSeenAt` уже
обновляется каждым ask-turn'ом → «3 минуты после последнего сообщения» получается автоматически.
Suspend/resume безопасен: чат в БД, ACP-сессия восстанавливается `loadSession(upstreamSessionId)`.

---

## Фаза 8. Recovery и наборы статусов

- `recoverActiveRuns` (`RunLifecycleService`): добавить `QUEUED` в
  `findByStatusInOrderByCreatedAtAsc(...)` — иначе зависший в очереди run после рестарта не
  поднимется (его подхватит шедулер, но лучше явно).
- Проверить, что `QUEUED` **не** попал в `TERMINAL` (`RunCodeEditService`) и учтён как «активный»
  в списке ограничения параллельных запусков (`RunLifecycleService`) — QUEUED занимает
  «слот проекта», это ожидаемо.
- `isTerminal` — QUEUED не терминальный, менять не нужно; убедиться, что переходы cancel/retry
  из QUEUED корректны (`cancelRun` уже покрывает всё, кроме COMPLETED/FAILED/CANCELLED).

---

## Фаза 9. Frontend
- Бейдж/лейбл статуса `QUEUED` («В очереди — ждём ёмкости») в картах и деталях run (там, где
  мапятся RunStatus).
- Gate chat: обработать стрим-событие `capacity` и HTTP 503 → показывать «агент занят, повторите»
  без записи в ленту чата, кнопка retry.

---

## Фаза 10. Тесты (`@SpringBootTest` + MockMvc, H2)
1. **Admission→QUEUED**: `acp_max_live_processes=1`, поднять run A (держит слот), запустить B на
   AI-ноде → B в `QUEUED (acp_capacity)`, node execution для ноды **не создан**, run A не тронут.
2. **Backstop**: смоделировать гонку (мок `hasCapacity=true`, `ensureRunProcess` кидает limit) →
   node execution `CANCELLED(capacity_requeue)`, run `QUEUED`.
3. **Шедулер**: A завершает/освобождает слот → `promote()` поднимает B
   (`QUEUED→RUNNING`, `dispatchProcessRunStep`), не больше `free` за тик.
4. **Gate chat cap**: ask при потолке → 503/`capacity`, agent-message не сохранён, повторный ask
   не задваивает user-message.
5. **Gate idle sweep**: гейт-процесс `IDLE` дольше `acp_gate_idle_timeout_seconds` → `suspendIdle`;
   следующий ask поднимает заново.
6. **Recovery**: `QUEUED` переживает `recoverActiveRuns`.
7. **ArchUnit** уже проверит слои — не нарушать (шедулер в `adapters.plugin.agent.acp` или
   `application.execution.service`, event — в application).

---

## Порядок мержа (инкрементально, каждый шаг зелёный)
1. Фаза 7 (короткий gate-idle) — изолированно, снимает давление сразу.
2. Фазы 1–3 (QUEUED + admission основной путь) + Фаза 8 + шедулер Фаза 5 (без event, только
   `@Scheduled`).
3. Фаза 4 (бэкстоп на гонку) + Фаза 2.3/5 event-пробуждение.
4. Фаза 6 (gate chat capacity) + Фаза 9 (frontend).
5. LRU-эвикт (2.2) и вынос init из-под лока (2.2/4.4) — как усиление.

---

## Открытые развилки на согласование
- **(а)** делать ли LRU-эвикт в первой итерации или отложить;
- **(б)** `AcpProcessLimitReachedException`/gate — переводить на 503 или оставить 409 и ввести 503
  только для нового `CapacityUnavailableException`;
- **(в)** интервал шедулера (предлагается 10с + event).

---

## Ключевые файлы (карта правок)
| Что | Файл |
|-----|------|
| Статус QUEUED | `domain/execution/RunStatus.java` |
| Поля run | `domain/execution/RunEntity.java` |
| Миграция | `resources/db/changelog/NNN-run-queued-capacity.sql` + `db.changelog-master.yaml` |
| Порт ёмкости | `application/execution/port/out/AcpProcessLifecyclePort.java` |
| Менеджер процессов, LRU, event | `adapters/plugin/agent/acp/AcpProcessManager.java` |
| Admission | `application/execution/service/RunStepService.java` |
| Переходы статуса | `application/execution/RunStateTxService.java` |
| Бэкстоп исключение | `application/execution/service/AiNodeExecutionService.java` |
| Шедулер очереди | `adapters/plugin/agent/acp/AcpCapacityScheduler.java` (new) |
| Gate chat | `application/execution/service/GateAskService.java` |
| REST 503 | `adapters/rest/GlobalExceptionHandler.java` |
| Gate idle-таймаут | `adapters/plugin/agent/acp/AcpProcessSweeper.java` |
| Настройки | `application/settings/SettingsService.java`, `application/settings/SystemSettingStore.java` |
| Recovery | `application/execution/service/RunLifecycleService.java` |
