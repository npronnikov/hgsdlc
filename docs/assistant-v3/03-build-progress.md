# AI-ассистент (feature/ai_assist) — прогресс и дорожная карта

> Ветка: `feature/ai_assist`. Документ обновляется по мере прохождения фаз.
> Связанные дизайн-доки: `00-context-management-concept.md`, `01-user-scenarios.md`, `02-gap-analysis.md`.
> Память сессии: `assistant-v3-context-mgmt`, `assistant-streaming-ndjson`, `user-prefers-simple` (в `~/.claude/.../memory/`).

Асистент — оверлей/окно чата в UI, работающее поверх **реального кодинг-агента через ACP** (`npx -y @agentclientprotocol/claude-agent-acp`, Claude Code, модель по умолчанию). До Phase 1 был статичной заглушкой с CANNED_REPLIES.

---

## 1. Статус сборки

| Фаза | Суть | Статус |
|------|------|--------|
| **0** | Локальный smoke ACP (стандартная модель): initialize → session/new → session/prompt | ✅ готово — «pong», ~18k input токенов (вкл. CC system prompt), 2880 cached |
| **1** | Минимальный реальный Claude (one-shot): `AssistantController` + `AssistantAcpAdapter` поверх переиспользованного `AcpClientSideConnection` | ✅ готово — UI прокси-цепь Vite:5173 → backend:8080 → Claude, «Hi there! 👋» |
| **2** | Реюз процесса/сессии: `AssistantAcpSessionStore` (LRU-кэш ACP-процесс+сессия на user id, MAX_SESSIONS=8, TURN_TIMEOUT=3мин) — multi-turn память, нет cold-spawn на каждый turn | ✅ готово — BLUEFISH вспоминается между запросами; T2=6с < T1=10с |
| **3** | Стриминг NDJSON: `POST /api/assistant/chat/stream` (StreamingResponseBody) + фронтовый `streamAssistantChat` (fetch+ReadableStream); отмена по disconnect; per-chunk вывод (рвано) | ✅ готово (+ баг-фиксы, см. ниже) |
| **4** | Persistence (conversations/messages) | ⏳ не начата |
| **5** | Frontend page-context wire (ассистент знает, с какой страницы его позвали) | ⏳ не начата |
| **6** | RBAC hard-prerequisite (`requireRunView` перед любым чтением run-context) | ⏳ не начата — **блокирует** 5/8/10 |
| **7** | Per-page skills (отдельная категория, не смешивать с 56 кодинг-скиллами) | ⏳ не начата |
| **8** | Context management mechanism (хэш-skip байт-стабильных элементов, tail+delta для append-heavy, EFFECTIVE budget из `usage_update.size`) | ⏳ не начата — **заблокирована** 6 и 10 |
| **10** | Cross-cutting hardening (редаксия секретов/PII, prompt-injection fencing, smoke S1/S3/S4/S5) | ⏳ не начата — **гейт перед prod и перед любым auto-fed run-context** |

### Баг-фиксы Phase 3 (все верифицированы end-to-end на :8081)
1. **P0 Content-Type** — `produces="application/x-ndjson"` не проставлял заголовок для голого `StreamingResponseBody` → фронт кидал «Unexpected stream content-type». Фикс: `ResponseEntity<StreamingResponseBody>` + `MediaType.APPLICATION_NDJSON`.
2. **abort-окно во время пауз генерации** — cancel срабатывал только когда летел чанк; на паузе модели turn-лок висел секунды→3мин (`ACP_TURN_ALREADY_ACTIVE`). Фикс: heartbeat 750мс (`{"type":"ping"}`) + цепочка отмены `abortPending→abortActiveTurn→store.cancel→adapter.cancel`; free-latency ~0.7–1.5с.
3. **Vite-прокси не форвардит завершение chunked-ответа** — fetch-reader никогда не получал `read.done` → `streamAssistantChat` не резолвился → `isTyping` зависал, 2-е сообщение блокировано. Фикс: `done`/`error` события = логический конец стрима → `reader.cancel()` в `finally` (не ждём close транспорта).
4. **Вывод чанков на UI** — каждый `message`-чанк сразу дописывается в assistant-пузырь через `setMessages(prev => prev.map append)` (рвано, без сглаживания). Промежуточные попытки (rAF-батчинг, затем typewriter-reveal со сглаживанием темпа генерации) реализовывались и **откатаны** по запросу пользователя — он предпочитает простое прямое решение без слоёв батчинга/сглаживания (см. memory `user-prefers-simple`).

---

## 2. Текущее состояние (как запустить и что работает)

```bash
# Backend (PostgreSQL основной, но для теста асистента годится H2 дефолт)
cd backend && SPRING_PROFILES_ACTIVE=postgres ./gradlew bootRun
#   (java НЕ на PATH на этой Mac — нужен JAVA_HOME=/opt/homebrew/opt/openjdk@21)
#   ВАЖНО: отключать ОБА shell-runner'а spring-shell, иначе bootRun падает на detached stdin:
#   --args='--spring.shell.noninteractive.enabled=false --spring.shell.interactive.enabled=false'

# Frontend
cd frontend && npm run dev   # → :5173, API-прокси → :8080
```

**Что работает сейчас:**
- Чат-оверлей асистента (stub-режим) ходит в реальный Claude через ACP.
- Multi-turn память в рамках жизни кэшированной сессии (per user id).
- Стриминг ответа чанками (рвано, по мере генерации модели), с отменой по закрытию/переключению.
- Не-стрим фолбэк `POST /api/assistant/chat` сохранён.
- gate-режим (`askGate`) не тронут — отдельный не-стрим эндпоинт.

**Аутентификация:** seed `admin / admin` (роль ADMIN). REST-ответы в конверте `{status,data,meta}`; стрим-эндпоинт отдаёт **сырой** `application/x-ndjson` (без конверта). Bearer из `localStorage['authToken']`.

---

## 3. Дорожная карта (оставшиеся задачи)

### Phase 4 — Persistence (conversations/messages)
- Liquibase-миграции **090+, 091+** (текущий max = `089-mcp-secret-history.sql`; регистрировать в `db.changelog-master.yaml`). Одна `ADD COLUMN` на `ALTER` для H2 (см. memory `h2-migration-multi-add-column`).
- Сущности `Conversation` / `Message` (domain, без Spring/Jackson), репозитории, persistence-адаптер.
- Сохранение истории чата (как минимум stub-режим; gate-режим уже персистится отдельно через `/gates/{id}/ask`).
- Гидрация истории при открытии чата (фронт уже умеет для gate-режима — `fetchGateChat`).
- **Лимит**: «next time» не определён сегодня (3 расходящихся lifetime: DB / in-memory AcpProcessManager / useRef) — зафиксировать в Phase 4 (см. gap-analysis P0).

### Phase 5 — Frontend page-context wire
- Ассистент должен знать, с какой страницы/контекста его позвали (flow-configurator, run-debug, gate, и т.д.), и передавать это в промпт.
- Сегодня stub-режим шлёт только `{message}` — бэкенд «слеп» к контексту (gap-analysis P0 «backend dead-on-arrival»).
- **Зависимость**: Phase 6 — любой auto-fed run-context требует `requireRunView`.

### Phase 6 — RBAC hard-prerequisite (БЛОКИРУЕТ 5/8/10)
- На КАЖДОЕ чтение run-context — `requireRunView` (иначе cross-tenant RBAC CVE возобновляется и становится персистентным; см. memory `assistant-v2-design` — `listRunSessions`/`bindOrCreate`).
- Это гейт: без него нельзя подавать в ассистент любой run-context (artifact, log, flow@version).

### Phase 7 — Per-page skills
- Отдельная категория skills (НЕ смешивать с 56 кодинг-скиллами — collision по description).
- Гранулярность = (component + intent + tab), не pathname.
- CI-lint полноты покрытия.
- Технически работает уже сейчас, но это НОВАЯ категория (gap-analysis idea #1).

### Phase 8 — Context management mechanism (ЗАБЛОКИРОВАНА 6 и 10)
- Фиксированный prefix-first append-only layout: `[system+page-skill+tools] → [byte-stable page-context, hash-skip] → [append-heavy delta tail] → [history recency] → [question]`.
- Элементы по мутабельности: byte-stable (flow@version, artifact@versionNo) → hash-skip дедуп; append-heavy (NodeLogResult/AuditQueryResult) → tail+delta от offset.
- EFFECTIVE budget из `usage_update.size` (НЕ сырые 50% окна).
- Staleness через детект session-reset, не по 50%-таймеру.
- v1 — lossless eviction; LLM-summariation — L3 last-resort.
- **НЕ воскрешать** migration 089 chunk-table (см. memory `assistant-v3-context-mgmt`).

### Phase 10 — Cross-cutting hardening (ГЕЙТ перед prod и перед auto-fed run-context)
- Редаксия секретов/PII (сегодня 0 редакторов — auto-fed run-context attacker-controlled).
- Prompt-injection fencing (trusted-data разметка; дедуп-skip делает инъекцию персистентной).
- Smoke-гейты ДО кода (gap-analysis §7.1): **S1** `session/load` retains context? **S3** claude-agent-acp emiteт `usage_update`? **S2** mcpConfigFingerprint kills run-process on ask? **S4/S5** Path A для gate-free / command-only runs.
- ACP-транспорт = **NO prompt-caching economics** (`cache_control` недоступен) → для cache-breakpoint-ов нужен прямой Messages-API адаптер (отдельное решение).

---

## 4. Ключевые технические решения (контекст для следующих фаз)

- **ACP-стриминг инкрементален**: ~559 токен-чанков на 250-словный ответ; TTFT ~7.7с, total ~18.5с; **бурстовый** (медианный inter-chunk gap 0мс) с multi-second паузами. Стриминг — НЕ backend-оптимизация (бэк делает больше работы за тот же turn), а UX (инкрементальный текст) + cancellation.
- **Cancel-мост** (verified): `onMessage` IOException → `AcpClientGoneException` (marker) → `AcpJsonRpcClient.readStdout` catch → `completePendingExceptionally` → `prompt().join()` падает → `catch` шлёт `session/cancel` → `finally` чистит `activeTurn`. Сердцебиение (750мс ping) закрывает окно abort-во-время-паузы.
- **Транспорт**: NDJSON > SSE > WS. SSE-автореоннект — **liability** для side-effecting agent turn (re-POST = двойной burn токенов / двойной tool-exec, как только `AcpTurnPolicy` выйдет за `ASK_AGENT`). Фронт: `fetch`+`ReadableStream` (НЕ EventSource — GET-only, нельзя Bearer).
- **NDJSON-контракт**: `{"type":"message","text"}` (на чанк), `{"type":"done","stopReason":"end_turn"}` (1 раз), `{"type":"error","code","message"}` (in-band; servlet JSON-error разрушил бы стрим — gap P1.14). Фронт закончивает стрим по терминальному событию (НЕ по close транспорта — Vite-прокси не закрывает chunked).
- **Per-chunk render (рвано)**: каждый `message`-чанк сразу дописывается в assistant-пузырь через `setMessages(prev => prev.map append)`. Без батчинга/сглаживания — по явному предпочтению пользователя (memory `user-prefers-simple`); choppy-вывод приемлем. (Промежуточные rAF-батчинг и typewriter-reveal реализовывались и откатывались.)
- **ACP-пробел**: `session/update` НЕ несёт `usage_update` → live token-cost в UI невозможен через стриминг.

---

## 5. Известный tech debt (отдельные задачи, не блокируют)

- **Spring-Security async noise**: `StreamingResponseBody` + Spring Security async error-dispatch → ~58 `AccessDeniedException` за turn в логе **после** коммита стрима (стрим не калечит, данные приходят). Лечится permisтом `/error` + ASYNC-диспетча в security-config или `AccessDeniedHandler` для async-пути.
- **JDT null-safety warning** на `MediaType.APPLICATION_NDJSON` в `AssistantController` — false-positive (Spring-константа не `@NonNull` для анализа JDT); javac компилит чисто.
- **CLAUDE.md устарел**: пишет «текущий максимум миграций — 051», по факту **089**.
- **Один WARN на abort**: `assistant turn failed [client disconnected]` / `assistant stream turn failed` — один за turn, полезно, не спам.
- **per-chunk render = O(chunks×messages) React-работы**: для типичных чатов (мало сообщений) пренебрежимо; для очень длинных ответов возможен лёгкий jank — принято как цена простоты по предпочтению пользователя.

---

## 6. Файлы Phase 1–3 (для навигации)

**Backend:**
- `adapters/rest/assistant/AssistantController.java` — `/chat` (не-стрим фолбэк) + `/chat/stream` (StreamingResponseBody, heartbeat, content-type, in-band errors).
- `adapters/plugin/assistant/AssistantAcpAdapter.java` — фасад (`ask`, `askStreaming`, `cancel`).
- `adapters/plugin/assistant/AssistantAcpSessionStore.java` — LRU-кэш сессий, `ask`/`askStreaming`/`cancel`, `@PreDestroy`.
- `adapters/plugin/agent/acp/AcpClientSideConnection.java` — переиспользован (prompt/onMessage-tap) + добавлен `abortActiveTurn`.
- `adapters/plugin/agent/acp/AcpJsonRpcClient.java` — `abortPending` (public) + DEBUG-ветка для `AcpClientGoneException`.
- `application/execution/exception/AcpClientGoneException.java` — NEW marker.
- `adapters/rest/GlobalExceptionHandler.java` — `AcpRuntimeException` → 503.

**Frontend:**
- `shared/api/request.ts` — `streamAssistantChat` (fetch+ReadableStream, terminal-event resolve, `reader.cancel()`).
- `shared/index.ts` — реэкспорт `streamAssistantChat`/`StreamAssistantEvent`.
- `domains/assistant/api/assistantApi.ts` — `streamAssistantMessage` → `/api/assistant/chat/stream`; `sendAssistantMessage` сохранён как фолбэк.
- `domains/assistant/hooks/useAssistantChat.ts` — stub-branch стримит per-chunk (рвано); gate-режим не тронут.

**Smoke-скрипты (вне репо):** `/tmp/acp_smoke.js`, `/tmp/acp_granularity.js`, `/tmp/verify_stream_fix.js`, `/tmp/verify_stream_granular.js`.
