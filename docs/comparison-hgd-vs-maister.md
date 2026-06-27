# Сравнение: Human Guided SDLC (HGD) vs MAIster

> Дата: 2026-06-26. Сравниваются два решения класса «control plane для кодинг-агентов»:
> - **HGD** — текущее решение в этом репозитории (`backend/`, `frontend/`, `docs/`).
> - **MAIster** — решение в папке `mAIster/`.
>
> Сравнение основано на чтении кода, схем БД (миграции), REST-контроллеров, фронтенд-страниц
> и проектной документации обоих решений. Для каждого критерия выставлен балл соответствия
> **0–5** и вес. Итоговый балл — средневзвешенный.

---

## 0. Краткое резюме (TL;DR)

Оба продукта решают одну задачу — **управляемое (human-guided) выполнение задач кодинг-агентами
с гейтами, аудитом и публикацией результата**. Но это решения разной зрелости концепции и охвата:

- **HGD** — сфокусированная, «вертикально законченная» платформа на классическом enterprise-стеке
  (Spring Boot / Java 21 / React). Сильна в **готовом A/B-бенчмарке агентов**, поддержке
  **российских агентов (GigaCode, Qwen)**, строгой гексагональной архитектуре с проверкой слоёв
  (ArchUnit) и реальном, обкатанном runtime с миграциями БД до `064`.
- **MAIster** — существенно более амбициозный и широкий «control plane» на современном
  TS-стеке (Next.js 16 / React 19 / отдельный supervisor-демон / ACP-протокол). Покрывает
  то, чего у HGD нет вовсе: **мультиагентную оркестрацию (swarm/consensus/run-trees), worktree-изоляцию
  с checkpoint/resume, vendor-neutral ACP, capability-materialization + guardrails, typed-artifacts +
  readiness-гейты, social board, domain-event outbox, MCP-фасад, мультипроектный портфель**.

**Итоговая взвешенная оценка соответствия (целевому классу «полноценный control plane»):**

| Решение  | Взвешенный балл | Нормировано (%) |
|----------|-----------------|-----------------|
| **MAIster** | **464.0 / 500** | **92.8 %** |
| **HGD**     | **351.0 / 500** | **70.2 %** |

> Важная оговорка: высокий балл MAIster отражает **широту охвата и проработанность архитектуры**.
> Многое в MAIster задокументировано как «Implemented», но часть инвариантов отложена
> (например, строгий enforcement capability — ADR-041; live-agent resume проверен только в spike,
> не в CI). HGD — **уже, но обкатаннее** в своей нише. См. раздел «Оговорки о зрелости».

---

## 1. Количественный обзор

| Метрика | HGD | MAIster |
|---|---|---|
| Стек backend | Spring Boot 3.3 / Java 21 | Next.js 16 (Route Handlers) + отдельный Fastify-демон `supervisor/` |
| Стек frontend | React + Vite + Ant Design + ReactFlow (JSX, без TS) | Next.js 16 / React 19 / HeroUI v3 / Tailwind 4 (TS strict) |
| БД / ORM | PostgreSQL / H2, JPA (Hibernate) + Liquibase | Postgres 16 / SQLite, Drizzle ORM |
| LOC backend (main) | ~41 000 (Java) | supervisor ~7 000 (TS) |
| LOC frontend / web (без тестов) | ~27 000 (JSX) | web ~218 000 (TS/TSX) |
| Тест-файлы | 88 (Java, ~20K LOC) | 827 (vitest + playwright) |
| Сущности / таблицы | 28 JPA-entity, миграции до `064` | домены в `docs/db/` + Drizzle schema |
| REST-контроллеры | 18 | Route Handlers + supervisor HTTP API (OpenAPI/AsyncAPI контракты) |
| Протокол агента | Прямой subprocess (`ProcessBuilder`) | Vendor-neutral **ACP** (`@agentclientprotocol`) |
| Поддерживаемые агенты | Claude, Qwen, **GigaCode**, Codex | Claude, Codex (ready) + Gemini/opencode/mimo (gated) |

**Вывод по объёму:** MAIster примерно в 3–4 раза больше по объёму прикладного кода и кратно шире
по числу доменов (40+ файлов `system-analytics` против 7 у HGD).

---

## 2. Критерии сравнения

Критерии сгруппированы по продуктовым осям класса «control plane для кодинг-агентов».
Шкала балла соответствия: **0** — нет; **1** — зачаточно; **2** — частично; **3** — базово рабочее;
**4** — сильно; **5** — образцово/полно.

| # | Критерий | Что оценивается |
|---|----------|-----------------|
| 1 | Архитектура и стек | Чистота слоёв, разделяемость, масштабируемость деплоя |
| 2 | Движок Flow | Модель графа, типы нод, маршрутизация, rework, визуальный редактор |
| 3 | Gates / HITL | Точки участия человека: approval, input, формы, takeover, inbox |
| 4 | Изоляция workspace + checkpoint/resume | Worktree/clone, восстановление сессии, reconciliation, GC |
| 5 | Интеграция кодинг-агентов | Протокол, набор агентов, роутинг моделей/провайдеров |
| 6 | Мультиагентная оркестрация | Swarm, consensus, run-trees, platform-agents, триггеры |
| 7 | Мультипроектность / портфель | N проектов на хост, портфельный обзор, авто-discovery |
| 8 | Каталог + версионирование/публикация | Rules/Skills/Flows, lifecycle, packages/pinning, publication pipeline |
| 9 | Артефакты + evidence + readiness | Типизация артефактов, доказательный граф, гейт готовности к промоушену |
| 10 | Безопасность / guardrails / capability | Materialization, read-only enforcement, trust, карантин агента |
| 11 | Наблюдаемость / аналитика автономности | Autonomy Score, correction-rate, дашборды |
| 12 | Benchmark / A-B | Сравнение прогонов агентов, вердикты, оценки |
| 13 | Внешний API / MCP / интеграции | Внешний API, scoped tokens, MCP-фасад, webhooks |
| 14 | Планировщик / триггеры / события | Cron, расписания прогонов, event-outbox/шина |
| 15 | Соц-слой / доска задач | Task board, связи задач, комментарии, подписки |
| 16 | Локализация (i18n) | Многоязычность |
| 17 | Зрелость кода / тесты / типизация | Покрытие тестами, статическая типизация, контроль слоёв |
| 18 | Документация | Полнота, контракты API, ADR, диаграммы |
| 19 | Auth / RBAC / multi-user governance | Аутентификация, роли, проектный scope, управление пользователями и членством |
| 20 | Audit / compliance / explainability | Audit trail, объяснимость решений runtime, forensic review и traceability |

---

## 3. Таблица баллов соответствия

| # | Критерий | Вес | HGD | MAIster | Взв. HGD | Взв. MAIster |
|---|----------|-----|-----|---------|----------|--------------|
| 1 | Архитектура и стек | 6 | 4.0 | 4.5 | 24.0 | 27.0 |
| 2 | Движок Flow | 8 | 3.5 | 5.0 | 28.0 | 40.0 |
| 3 | Gates / HITL | 7 | 4.0 | 5.0 | 28.0 | 35.0 |
| 4 | Изоляция workspace + checkpoint | 7 | 3.5 | 5.0 | 24.5 | 35.0 |
| 5 | Интеграция кодинг-агентов | 7 | 3.5 | 5.0 | 24.5 | 35.0 |
| 6 | Мультиагентная оркестрация | 7 | 1.0 | 5.0 | 7.0 | 35.0 |
| 7 | Мультипроектность / портфель | 5 | 3.0 | 5.0 | 15.0 | 25.0 |
| 8 | Каталог + версионирование | 5 | 4.5 | 4.5 | 22.5 | 22.5 |
| 9 | Артефакты + readiness | 5 | 3.5 | 5.0 | 17.5 | 25.0 |
| 10 | Безопасность / guardrails | 6 | 3.0 | 5.0 | 18.0 | 30.0 |
| 11 | Наблюдаемость / автономность | 3 | 3.5 | 4.0 | 10.5 | 12.0 |
| 12 | Benchmark / A-B | 4 | **5.0** | 1.0 | 20.0 | 4.0 |
| 13 | Внешний API / MCP | 4 | 3.5 | 5.0 | 14.0 | 20.0 |
| 14 | Планировщик / триггеры / события | 4 | 3.5 | 5.0 | 14.0 | 20.0 |
| 15 | Соц-слой / доска задач | 2 | 2.0 | 5.0 | 4.0 | 10.0 |
| 16 | Локализация (i18n) | 1 | 2.0 | 4.5 | 2.0 | 4.5 |
| 17 | Зрелость кода / тесты / типизация | 4 | 4.0 | 4.5 | 16.0 | 18.0 |
| 18 | Документация | 3 | 3.5 | 5.0 | 10.5 | 15.0 |
| 19 | Auth / RBAC / governance | 6 | 4.0 | 4.5 | 24.0 | 27.0 |
| 20 | Audit / compliance / explainability | 6 | 4.5 | 4.0 | 27.0 | 24.0 |
| | **ИТОГО** | **100** | | | **351.0** | **464.0** |
| | **Нормировано (%)** | | | | **70.2 %** | **92.8 %** |

---

## 4. Подробный разбор по критериям

### 1. Архитектура и стек — HGD 4.0 / MAIster 4.5
- **HGD**: строгая гексагональная архитектура (`domain` / `application` / `adapters`), правила слоёв
  принудительно проверяются `ArchitectureTest` (ArchUnit): `domain` не зависит от Spring/Jackson,
  `application` — от adapters/JPA/spring.web. Единый деплой-артефакт (Spring Boot) + SPA. Просто и предсказуемо.
- **MAIster**: явное разделение на `web/` (Next.js, UI + Route Handlers + Drizzle, без долгоживущих процессов)
  и `supervisor/` (отдельный Node-демон, владеет ACP-сессиями и процессами агентов, может жить на другом хосте).
  Это лучше масштабируется под долгоживущие агент-процессы, но конструкция сложнее в эксплуатации.
- **Итог**: у HGD — образцовый контроль слоёв в монолите; у MAIster — более масштабируемое разделение
  под специфику «процессы агентов живут долго». Небольшой перевес MAIster за разделение ответственности.

### 2. Движок Flow — HGD 3.5 / MAIster 5.0
- **HGD**: 5 типов нод (`ai`, `command`, `human_approval`, `human_input`, `terminal`), маршрутизация через
  `NodeExecutionRouter`, пошаговая итерация `RunStepService`, rework-инструкции, skip-gates, debug-режим,
  revisit/checkpoint. Flow описывается YAML → `FlowYamlParser` → `FlowModel`. Визуальный редактор есть
  (`FlowEditor.jsx` на ReactFlow). Модель ближе к линейному графу с гейтами.
- **MAIster**: типизированный **граф** нод (`ai_coding | judge | cli | check | human | form | orchestrator | consensus`),
  именованные `transitions`, **bounded rework** циклы, dynamic routing, поддержка legacy линейного `steps[]`,
  компиляция обоих в единый `FlowGraph`, версионирование движка (engine `1.5.0`), визуальный редактор
  **Flow Studio** с draft→publish. Это заметно более выразительная и формализованная модель.
- **Итог**: ключевое преимущество MAIster — выразительность графа (consensus/orchestrator/judge как
  first-class ноды) и версионирование движка.

### 3. Gates / HITL — HGD 4.0 / MAIster 5.0
- **HGD**: `human_approval` (создаёт гейт, ждёт решения, показывает git-diff через `GitReviewService`) и
  `human_input` (ждёт данных). Есть **Ask Agent / gate chat** (`GateAskService`, миграция `047-gate-chat-messages`),
  инбокс гейтов (`GatesInbox.jsx`), формы (`HumanFormViewer`). Сильная, рабочая HITL-модель.
- **MAIster**: гибридный HITL — ACP `requestPermission` (live-разрешения) + form/human ноды через durable-артефакты;
  `hitl_requests` таблица, HITL-Inbox по проекту, **manual takeover** (M11b: ревьюер забирает worktree, правит локально,
  возвращает на ре-валидацию), idle-checkpoint (`NeedsInput → NeedsInputIdle → resume`), HITL-over-MCP.
- **Итог**: HGD закрывает «классический» HITL хорошо; MAIster добавляет live-permission через протокол,
  ручной перехват и HITL через внешний API/MCP.

### 4. Изоляция workspace + checkpoint/resume — HGD 3.5 / MAIster 5.0
- **HGD**: рабочее пространство на прогон (`WorkspaceService`, `RevisitWorkspaceService`), revisit-checkpoint
  (миграции `053`, `057`), recovery активных run при старте приложения и **CLI-level resume** агент-сессий
  через сохранённый `agent_session_id` и `--resume`. Изоляция — на уровне отдельной рабочей копии.
  Нет `git worktree`, нет ACP-level/live resume и нет reconciliation рабочих копий как отдельного контура.
- **MAIster**: **git worktree** изоляция (тонкая обёртка над `git worktree add/remove/list`), **checkpoint/resume**
  на уровне ACP-протокола (`session/resume` по `acp_session_id`), reconciliation при старте (runs vs `git worktree list`
  vs live-сессии супервизора → `Crashed`), cron-GC старых worktree, scratch-runs, workbench lifecycle
  (`stop | archive | drop | snapshot-commit | export-branch | handoff-branch`).
- **Итог**: существенный перевес MAIster — продуманный жизненный цикл рабочего пространства и восстановление
  после перезапуска обоих сервисов.

### 5. Интеграция кодинг-агентов — HGD 3.5 / MAIster 5.0
- **HGD**: 4 стратегии через прямой subprocess: `ClaudeCodingAgentStrategy`, `QwenCodingAgentStrategy`,
  **`GigacodeCodingAgentStrategy`** (российский агент — важно для RU-рынка), `CodexCodingAgentStrategy`.
  Учёт токенов (`064-runtime-token-usage`). Интеграция жёстко связана с CLI каждого агента.
- **MAIster**: vendor-neutral **ACP** (`@agentclientprotocol/sdk`), один процесс-адаптер на сессию;
  `claude`/`codex` — ready, `gemini`/`opencode`/`mimo` — gated; роутинг моделей (env-router z.ai GLM / OpenRouter,
  опционально CCR multi-provider), каталог провайдеров (`anthropic`/`openai`/`*_compatible`), снапшот раннера в прогон.
- **Итог**: MAIster выигрывает за счёт стандартизации (ACP) и роутинга провайдеров; **у HGD уникальное
  преимущество — поддержка GigaCode** (нет аналога у MAIster).

### 6. Мультиагентная оркестрация — HGD 1.0 / MAIster 5.0
- **HGD**: отсутствует. Нет swarm, consensus, run-trees, platform-agents. Один агент на ноду.
- **MAIster**: оркестратор-ноды, **consensus** (проверка плана несколькими агентами до запуска),
  governed run-trees, persistent **swarm**, **platform agents** (`.md`-агенты внутри flow-пакетов,
  package-qualified ids, 5 триггеров: manual/cron/domain-event/webhook/flow-node, отдельный бюджет
  конкурентности).
- **Итог**: целая ось, которой у HGD нет; для MAIster это центральная заявленная ценность.

### 7. Мультипроектность / портфель — HGD 3.0 / MAIster 5.0
- **HGD**: есть `Project`-сущность, страница `Projects.jsx`, привязка API-ключей к проектам
  (`056-api-key-allowed-projects`). Но портфельный обзор как продуктовая фича не выражен.
- **MAIster**: first-class мультипроектность — реестр N проектов на хост, каждый со своим `maister.yaml` v2,
  авто-discovery (`MAISTER_PROJECTS_DIR`, рекурсивный скан), **portfolio home** (грид всех активных workspace
  по всем проектам), доска по проекту, «Needs you (N)» по всем проектам.
- **Итог**: у MAIster мультипроектность — несущая конструкция, у HGD — вспомогательная.

### 8. Каталог + версионирование/публикация — HGD 4.5 / MAIster 4.5 (паритет)
- **HGD**: зрелый каталог Rules/Skills/Flows с `lifecycle_status`, **publication pipeline**
  (миграции `031`, `032`), immutability опубликованных версий (`027`), fork/scope (`036`),
  публикация в git-репозиторий каталога через PR. Сильная, обкатанная модель.
- **MAIster**: Flow как **plugin-пакеты** (git-репо, pinned по тегу `v1.2.3`), системный кэш
  `~/.maister/flows/<id>@<tag>/` + symlink в проект, in-app authored-каталог + Flow Studio,
  draft→publish content-addressed. PR-в-каталог — в roadmap.
- **Итог**: разные философии (DB-каталог с publication-pipeline у HGD vs git-pinned пакеты у MAIster),
  обе сильны. Паритет.

### 9. Артефакты + evidence + readiness — HGD 3.5 / MAIster 5.0
- **HGD**: артефакты с upsert по node-key (`022`, `024`), просмотр (`ArtifactViewer.jsx`), есть
  **контракты выхода нод**: валидация `produced_artifacts`, `expected_mutations` и `execution_context`
  с ошибкой `NODE_VALIDATION_FAILED`. Но нет формального типизированного evidence-графа и отдельного
  readiness-гейта на промоушен.
- **MAIster**: **typed `artifact_instances`** с validity-FSM, enforcement «produced-output», 6 видов гейтов
  (`command_check | skill_check | ai_judgment | artifact_required | external_check | human_review`,
  blocking/advisory), **readiness-гейт** на промоушен с калибровкой вердикта.
- **Итог**: у MAIster — доказательный граф готовности к промоушену; у HGD артефакты есть, но без формального
  readiness-контура.

### 10. Безопасность / guardrails / capability — HGD 3.0 / MAIster 5.0
- **HGD**: документ agent-security-policy, **редизайн карантина AI-агента** (свежий коммит `4353416`),
  сканер env-переменных в инструкциях (`AiInstructionEnvVarScanner`), API-ключи. База есть.
- **MAIster**: **capability materialization** (per-session `settings.local.json` + ACP `mcpServers`),
  guardrail-хуки на ACP-seam, **3-слойный read-only enforcement** (L1 supervisor inline, L2 deny-rules,
  L3 dirty-watchdog → карантин в одной транзакции), two-axis trust (`trust_status` + `exec_trust`),
  ephemeral agent tokens. (Оговорка: строгий enforcement отложен — ADR-041.)
- **Итог**: MAIster существенно глубже по модели безопасности агентов.

### 11. Наблюдаемость / аналитика автономности — HGD 3.5 / MAIster 4.0
- **HGD**: страницы `Autonomy.jsx`, `DeltaSummary.jsx`, `Overview.jsx`, дашборд-домен,
  готовый `model-performance-executive-report.html`. Прикладная аналитика есть.
- **MAIster**: **Observatory** (read-only Autonomy Score, correction-rate, signal clusters).
- **Итог**: близко; небольшой перевес MAIster за оформленность как отдельного домена.

### 12. Benchmark / A-B — HGD 5.0 / MAIster 1.0  ← **сильная сторона HGD**
- **HGD**: **полноценный реализованный** benchmark-домен: `BenchmarkCaseEntity`, `BenchmarkRunEntity`,
  `BenchmarkVerdict`, decision-scores (`048`), rerun (`051`), комментарии (`044`), артефакты кейса (`043`, `045`),
  страницы `Benchmark.jsx` / `BenchmarkLab.jsx`. A/B-сравнение прогонов агентов — рабочая фича.
- **MAIster**: **A/B benchmark отнесён к Phase 2** (не построен).
- **Итог**: единственная крупная ось, где HGD убедительно впереди.

### 13. Внешний API / MCP / интеграции — HGD 3.5 / MAIster 5.0
- **HGD**: `ExternalRuntimeController`, API-ключи со scope по проектам (`054`, `056`), inbound/outbound
  **webhooks** (`061`–`063`, `InboundWebhookReceiverController`, `OutboundHookEntity`).
- **MAIster**: `/api/v1/ext/*`, scoped project tokens, **MCP-фасад** (HITL и комментарии через MCP:
  `hitl_list`/`hitl_respond`, `comment_*`), `.mcp.json` (github/filesystem/postgres/chrome/playwright),
  outbound webhooks как generic-примитив.
- **Итог**: у MAIster интеграционный слой шире (особенно MCP-фасад как способ управлять платформой из агентов).

### 14. Планировщик / триггеры / события — HGD 3.5 / MAIster 5.0
- **HGD**: расписания прогонов (`060-run-schedules`, `RunScheduleDispatchJob`, `Schedule.jsx`), webhook-хуки.
- **MAIster**: единый **полиморфный cron-tick** (`system_sweep | command | agent_tick | flow_run | run_schedule`),
  **domain-event outbox / shared trigger bus** (append-only `domain_events` в той же транзакции, per-consumer
  курсор-диспетчер, at-least-once), пользовательские cron-расписания задач.
- **Итог**: у MAIster — полноценная событийная шина и единый планировщик; у HGD — точечные расписания.

### 15. Соц-слой / доска задач — HGD 2.0 / MAIster 5.0
- **HGD**: инбоксы гейтов/запросов (`GatesInbox`, `Requests`), но нет канбан-доски задач, связей и комментариев.
- **MAIster**: **social board** — `KEY-N` идентичность задач, типизированные связи, блокирующие запуск,
  комментарии с mention-expansion, авто-подписки, per-recipient inbox + «Needs you», страница задачи,
  канбан-стилизованная доска (4 состояния → 7 колонок), task↔run 1:N (retry-loop).
- **Итог**: у MAIster это отдельный проработанный домен; у HGD — отсутствует как продукт.

### 16. Локализация (i18n) — HGD 2.0 / MAIster 4.5
- **HGD**: UI фактически на русском, без формального i18n-фреймворка (моноязычно).
- **MAIster**: **EN + RU с первого дня** (required per `web/CLAUDE.md`), формальный i18n (`messages/`, `i18n/`).
- **Итог**: MAIster двуязычен по дизайну.

### 17. Зрелость кода / тесты / типизация — HGD 4.0 / MAIster 4.5
- **HGD**: статически типизирован (Java), ArchUnit-контроль слоёв, 88 тест-классов (~20K LOC),
  snapshot-regression тесты, `@SpringBootTest` + MockMvc + H2.
- **MAIster**: TS strict (без `any` без `// FIXME(any)`), **827 тест-файлов** (vitest + playwright E2E),
  типизированная error-taxonomy (`MaisterError` с дискриминированным `code`).
- **Итог**: оба зрелые; у MAIster больше тестов и сквозная типизация, у HGD — строгий контроль архитектуры.

### 18. Документация — HGD 3.5 / MAIster 5.0
- **HGD**: `docs/analytics/` (architecture, decisions×12, 7 system-analytics), spec, agent-инструкции,
  DBML, C4-диаграммы. Хорошо.
- **MAIster**: VISION + PRODUCT_VIEW, **40+ файлов system-analytics**, OpenAPI + AsyncAPI контракты,
  ADR, ERD по доменам, screens-reference, отдельные `CLAUDE.md`/`AGENTS.md` для AI-разработки.
- **Итог**: документация MAIster существенно полнее и контрактно-ориентирована.

### 19. Auth / RBAC / multi-user governance — HGD 4.0 / MAIster 4.5
- **HGD**: полноценный auth-домен с login/logout/me, сессиями, ролями `ADMIN / FLOW_CONFIGURATOR /
  PRODUCT_OWNER / TECH_APPROVER`, admin CRUD пользователей, project-scoped API keys и роль-ориентированной
  маршрутизацией гейтов. Это сильнее, чем было видно в исходной версии сравнения, но модель пока ближе к
  role-based governance, чем к детализированному ACL/RBAC по действиям и членству.
- **MAIster**: помимо auth, проектного scope и токенов, отдельно выражены project membership / identity-access,
  multi-user governance и более широкий слой портфельного управления доступом.
- **Итог**: обе системы зрелые по базовому auth/governance; у MAIster небольшой перевес за более широкую
  multi-project / membership-модель, у HGD уже сильная ролевая модель и project-scoped API keys.

### 20. Audit / compliance / explainability — HGD 4.5 / MAIster 4.0
- **HGD**: одна из недооценённых сильных сторон. Есть подробный `audit_events`-trail, sequence-based trace
  по run, отдельные страницы аудита (`AuditRuntime`, `AuditAgent`, `AuditReview`), объяснимые события runtime
  (`prompt_package_built`, `agent_invocation_started`, `gate_opened`, `transition_applied`, `run_failed` и т.д.)
  и хорошая forensic-поверхность для разбора «что именно сделал агент и почему flow ушёл дальше».
- **MAIster**: аудит и traceability тоже сильны, но основной акцент сделан на orchestration/workbench/readiness;
  forensic review размазан между observability, review-comments, HITL и workbench-доменами.
- **Итог**: здесь HGD получает заслуженный перевес как более явно audit-centric платформа.

---

## 5. Где что выигрывает (сводка)

### Сильные стороны HGD
- ✅ **Готовый A/B-бенчмарк агентов** (у MAIster — Phase 2).
- ✅ **Поддержка GigaCode и Qwen** — критично для российского рынка (у MAIster нет GigaCode).
- ✅ **Строгий контроль архитектуры** (ArchUnit), предсказуемый монолит на знакомом enterprise-стеке.
- ✅ **Зрелый publication-pipeline каталога** Rules/Skills/Flows в БД с immutability и fork/scope.
- ✅ **Сильная ролевая модель и project-scoped API keys** для управляемого enterprise-сценария.
- ✅ **Выраженный audit/compliance слой**: подробный runtime audit trail и удобная forensic-поверхность.
- ✅ Меньше движущихся частей в эксплуатации (один backend + SPA + БД).

### Сильные стороны MAIster
- ✅ **Мультиагентная оркестрация** (swarm/consensus/run-trees/platform-agents) — целая ось, отсутствующая у HGD.
- ✅ **Worktree-изоляция + checkpoint/resume** через ACP, reconciliation после рестарта.
- ✅ **Vendor-neutral ACP** + роутинг провайдеров/моделей (env-router/CCR).
- ✅ **Typed artifacts + readiness-гейт** (доказательный граф готовности к промоушену).
- ✅ **Глубокая модель безопасности агентов** (capability materialization, 3-слойный read-only, trust).
- ✅ **Мультипроектный портфель**, social board, domain-event шина, MCP-фасад, единый планировщик.
- ✅ **i18n EN+RU**, обширная контрактная документация (OpenAPI/AsyncAPI/ADR/ERD).

---

## 6. Оговорки о зрелости (важно для честной интерпретации баллов)

1. **Широта ≠ обкатанность.** Высокий балл MAIster — это прежде всего охват и проработка архитектуры.
   Часть инвариантов в документации помечена как отложенная: строгий enforcement capability — **ADR-041**;
   live-agent resume проверен только в M0-spike, в CI — через mock-адаптер; structured `vars` для agent/cli
   нод ещё не заполняются (P1 roadmap).
2. **HGD — «уже, но глубже в своей нише».** Реальный runtime с миграциями до `064`, обкатанный бенчмарк,
   рабочая HITL-петля, recovery/resume на CLI-уровне, сильный audit-trail, поддержка RU-агентов.
   Это законченная вертикаль, а не широкий каркас.
3. **Разные целевые пользователи.** MAIster таргетирует «solo-technical CEO/CIO/staff-eng», управляющего
   **портфелем проектов и роем агентов**. HGD ближе к команде (PO / Tech Approver / Flow Configurator /
   Admin) на **одном продукте** с акцентом на ревью, аудит и сравнение агентов.
4. **Стоимость владения.** MAIster сложнее эксплуатировать (web + supervisor-демон + ACP-адаптеры + опц. CCR),
   но лучше масштабируется под долгоживущие агент-процессы. HGD проще развернуть и сопровождать.

---

## 7. Рекомендации

- Если цель — **широкий control plane** с мультиагентностью, мультипроектностью и worktree-изоляцией,
  ориентир и эталон фич — **MAIster**. Наиболее ценные к заимствованию в HGD по приоритету:
  1. **Worktree-изоляция + checkpoint/resume** (крупнейший разрыв по надёжности runtime).
  2. **Typed artifacts + readiness-гейт** (формализация «AI сделал правильно?»).
  3. **Capability materialization + read-only enforcement** (безопасность агентов).
  4. **Граф-движок с consensus/judge-нодами** и версионированием движка.
  5. **MCP-фасад** для управления платформой из агентов.
- Если цель — **сравнение и валидация агентов на RU-стеке** (включая GigaCode) с понятным enterprise-деплоем,
  **HGD уже силён** и его уникальные преимущества (benchmark, GigaCode) стоит сохранить и не терять при
  заимствовании идей из MAIster.
- **Гибридный путь:** оставить ядро HGD (бенчмарк + RU-агенты + строгая архитектура) и поэтапно перенять
  из MAIster worktree/checkpoint, readiness-гейты и capability-безопасность.

---

*Методология: баллы выставлены на основе чтения исходного кода (Java/JSX для HGD; TS/TSX для MAIster),
схем БД (Liquibase-миграции / Drizzle + docs/db), REST-контроллеров и проектной документации обоих решений.
Веса отражают значимость оси для класса «полноценный control plane для кодинг-агентов». Шкала 0–5.*

---

# Приложение A. Углублённый разбор и план развития HGD

> Это приложение отвечает на пять прикладных вопросов и даёт два финальных вывода.
> Все рекомендации привязаны к фактическому коду HGD (со ссылками на файлы).
>
> **Терминологическая оговорка:** в вопросе №1 «ACL» трактуется как **ACP** (Agent Client Protocol) —
> именно он сквозная тема сравнения и сильная сторона MAIster. Если имелся в виду Access Control List
> (модель прав доступа) — скажите, разберу отдельно (короткий ответ: у HGD уже есть ролевая модель
> `ADMIN / FLOW_CONFIGURATOR / PRODUCT_OWNER / TECH_APPROVER` + API-ключи со scope по проектам, и до
> полноценного ACL/RBAC её можно довести добавлением action-level permissions без структурной ломки).

---

## A.1. ACP: что это и можно ли перевести HGD на ACP

### Что такое ACP
**ACP (Agent Client Protocol)** — vendor-neutral протокол (спецификация Zed, npm-орг
`@agentclientprotocol`) для двусторонней потоковой связи «хост ↔ кодинг-агент». Вместо «запустил CLI,
дождался, прочитал stdout» хост держит **живую сессию** и обменивается типизированными событиями:
- `session/new`, `session/resume` — создание/восстановление сессии;
- `session/update` — поток событий (текст, tool-calls, изменения файлов) для стриминга в UI;
- `session/request_permission` — **агент в реальном времени спрашивает разрешение** (запустить команду,
  тронуть файл) — хост решает live (это и есть «настоящий» live-HITL);
- адаптеры под конкретных агентов (`claude-agent-acp`, `codex-acp`) превращают проприетарные агенты
  в единый wire-протокол.

### Как сейчас устроено в HGD
HGD запускает агента **синхронным subprocess'ом**: `DefaultProcessExecutionAdapter` через `ProcessBuilder`
([DefaultProcessExecutionAdapter.java](../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/DefaultProcessExecutionAdapter.java)),
команду собирает стратегия агента
([ClaudeCodingAgentStrategy.java](../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/ClaudeCodingAgentStrategy.java)).
Модель: «дай промпт → дождись завершения → прочти stdout/диф». Это **batch**, а не интерактив.

**Важный нюанс (плюс HGD):** HGD уже умеет cross-process continuity сессии через нативные CLI-флаги —
`appendSessionCommand()` добавляет `--session-id <uuid>` / `--resume <uuid>`. Это ровно тот механизм,
который MAIster в своём spike признал работающим для **raw CLI** (а вот ACP-адаптер `--resume` игнорирует,
и им пришлось городить `session/resume` на уровне протокола). То есть «дешёвый resume» у HGD **уже есть** —
и это не тот аргумент, ради которого стоит идти в ACP.

### Уточнение по агентам: ACP есть у всех четырёх (включая Qwen и GigaCode)
> **Корректировка предыдущей версии.** Ранее в этом разделе предполагалось, что ACP-адаптеры есть только
> у Claude/Codex, а Qwen/GigaCode придётся оставлять на batch-subprocess. Это **неверно**: у **Qwen есть
> ACP**, а **GigaCode — форк Qwen** и наследует тот же ACP. То есть **все четыре агента HGD (Claude, Codex,
> Qwen, GigaCode) могут работать через ACP**.

Это меняет вывод в сильную сторону: переход на ACP **может быть единообразным** — один адаптерный слой
для всех агентов, а не «ACP для Claude/Codex + subprocess для остальных». Гибрид перестаёт быть
вынужденным; subprocess можно оставить лишь как fallback на случай недоступности ACP-адаптера в конкретной
инсталляции (важно для on-prem), а не как постоянный режим для двух агентов.

### Зачем нужен live-HITL — и какую проблему он реально решает
Сейчас HITL у HGD — **на границах нод**: агент отработал всю ноду целиком, и только потом человек видит
результат на гейте. Проблема такой модели — **«уже поздно»**: агент мог за один шаг сделать необратимое
или потратить много токенов в неверном направлении, а человек узнаёт об этом постфактум.

**Live-HITL** (через ACP `session/request_permission`) переносит участие человека *внутрь* шага, в момент,
когда агент собирается сделать опасное/спорное действие. Конкретные сценарии, где это критично:

1. **Опасные/необратимые операции.** Агент собрался выполнить `rm -rf`, `DROP TABLE`, `git push --force`,
   `terraform apply`, удалить файл-миграцию — человек подтверждает/запрещает **до** выполнения, а не
   разгребает последствия после.
2. **Выход за границы задачи.** Агент собрался тронуть файл вне ожидаемой области (например, лезет в
   `infra/` при задаче по `frontend/`) — live-permission ловит это сразу.
3. **Экономия токенов/времени.** Агент пошёл по заведомо неверному пути (не туда полез) — человек
   останавливает на третьей минуте, а не ждёт завершения 20-минутного шага и реворка.
4. **Доступ к чувствительному.** Агент хочет прочитать секреты/ENV/прод-конфиг — решение принимается live.
5. **Развилки внутри шага.** Агент спрашивает «применить вариант A или B?» — человек отвечает, не прерывая
   сессию (и не теряя контекст агента).

**Важная оговорка — нужен ли он именно HGD?** Live-HITL ценен прежде всего при **автономном/доверенном**
исполнении в чувствительной среде (прод-доступы, необратимые операции). Если HGD работает в изолированном
worktree (A.2) с read-only-ограничениями и финальным гейтом-ревью diff'а, то **бо́льшую часть
безопасности даёт изоляция, а не live-разрешения**. Поэтому приоритет live-HITL — **средний**: это не
«must have» для базового сценария, а усиление для автономных/опасных режимов. Стриминг хода работы
(`session/update` → SSE) даёт ценность раньше и дешевле.

### Прочие выгоды ACP (помимо live-HITL)
1. **Стриминг хода работы** в UI (живой `RunConsole.jsx`) вместо «дождались — показали лог» — видно, что
   агент делает прямо сейчас (можно вмешаться/отменить).
2. **Vendor-neutrality** — один адаптерный слой вместо отдельной стратегии под каждый CLI; новые
   ACP-совместимые агенты подключаются без новой стратегии.
3. **Структурированные события** (tool-calls, file-changes) вместо парсинга stdout.

### Можно ли перевести? — Да, эволюционно, не «big bang»
Архитектура HGD к этому **готова на уровне портов**: агенты уже спрятаны за абстракцией
`CodingAgentPort`/`ProcessExecutionPort`. ACP — это **новая реализация того же порта**, а не переписывание.

**Главная сложность — не протокол, а жизненный цикл процесса.** Сейчас агент живёт ровно один шаг и
блокирует поток исполнения (`RunStepService` итерирует синхронно). ACP-сессия живёт долго и асинхронна.
HGD придётся завести компонент-владелец живых сессий — по сути аналог `supervisor/` из MAIster
(отдельный бин-демон в backend или сайдкар), который держит ACP-процессы, мостит `session/update` в SSE,
а `request_permission` — в существующий гейт-механизм (`GateAskService` уже умеет диалог агент↔человек —
это естественная точка приземления live-permission).

**Рекомендуемая стратегия — единый ACP-адаптер для всех агентов, поэтапно:**

| Этап | Что делаем | Сложность |
|---|---|---|
| 1 | `AcpCodingAgentStrategy` — единая ACP-реализация порта для Claude/Codex/Qwen/GigaCode | Средняя |
| 2 | `AgentSessionSupervisor`-бин: владеет процессами, heartbeat, reconcile | **Высокая** |
| 3 | Мостить `session/update` → SSE в `RunConsole` (стриминг — внедрять первым, выгода ранняя) | Средняя |
| 4 | `request_permission` → `GateAskService`; live permission-гейт как новый `GateKind` | Средняя |
| 5 | Subprocess оставить как fallback (нет ACP-адаптера в инсталляции) | Низкая |

**Вывод:** переводить **можно и стоит** — и теперь **единообразно для всех четырёх агентов** (ACP есть у
Claude, Codex, Qwen, GigaCode). Порядок по выгоде/стоимости: сначала **стриминг** (этапы 1–3, ранняя
польза), потом **live-HITL** (этап 4, средний приоритет — нужен в основном для автономных/опасных
режимов). Subprocess — fallback, а не постоянный режим.

---

## A.2. Перевод на git worktree (в т.ч. ради мультипроектности)

### Как сейчас
Git-операции HGD делает через `ProcessExecutionPort` с `workingDirectory` и **per-run git-lock**
(`ReentrantLock` по `runId` в `DefaultProcessExecutionAdapter`), файловые операции — через `WorkspacePort`
([WorkspacePort.java](../backend/src/main/java/ru/hgd/sdlc/application/shared/port/out/WorkspacePort.java)).
Рабочая копия — отдельная директория на прогон; есть `RevisitWorkspaceService` и
`AgentWorkspaceQuarantineService`. То есть «директория-на-прогон» уже есть, нет именно **worktree-механики**.

### Что даёт `git worktree`
- **Дешёвая изоляция**: `git worktree add <path> <branch>` создаёт рабочую копию, разделяющую один `.git`,
  без полного `clone` на каждый прогон → меньше диска и времени.
- **Параллельные прогоны на одном репозитории** без конфликтов рабочих директорий — это **прямой энейблер
  мультипроектности и конкурентности**: N задач по одному проекту = N worktree.
- **Чистый GC**: `git worktree remove` + `prune` вместо ручного удаления деревьев.
- **Reconciliation**: `git worktree list` ↔ таблица runs ↔ живые сессии — ровно паттерн MAIster для
  пометки «осиротевших» прогонов `Crashed` после рестарта.

### Нужно ли — Да, это одно из самых выгодных/дешёвых улучшений
Изменение **локализовано**: новый порт `WorktreePort` (тонкая обёртка над `git worktree add/remove/list`)
+ правка `WorkspaceService`, где сейчас готовится директория прогона. Доменная модель почти не меняется
(добавить `worktreePath` в `RunEntity`, миграция `065`). Слоёвых нарушений нет — git уже за портом.

**Что обязательно идёт в комплекте:**
1. **Cap конкурентности** (`MAISTER_MAX_CONCURRENT_RUNS`-аналог) — иначе параллельные worktree съедят
   RAM/токены. У HGD сейчас глобального семафора прогонов нет — это надо добавить вместе с worktree.
2. **Reconciliation на старте** (`git worktree list` vs runs) — пометка `Crashed`/recover.
3. **Cron-GC** старых worktree — у HGD уже есть планировщик (`RunScheduleDispatchJob`), есть куда повесить.

### Как будет работать рантайм на worktree (пошагово)

Модель меняется с «директория-на-прогон» на «**worktree-на-прогон поверх общего bare/основного репо**».
Жизненный цикл прогона:

1. **Регистрация проекта.** Один раз клонируется/регистрируется основной репозиторий проекта
   (`projects.repo_path`). Это «материнский» `.git`, общий для всех worktree этого проекта.
2. **Старт прогона (`POST /runtime/runs`).** Прекондишены: проект активен, рабочее дерево чистое, ветка
   и путь worktree свободны, **глобальный cap не превышен**. Затем:
   `git worktree add <runs-root>/<runId> -b <branchPrefix>/<runId> <targetBranch>`.
   В `RunEntity` сохраняются `worktreePath` и `branch`. Все ноды прогона исполняются с
   `workingDirectory = worktreePath` — это **единственное изменение для `ProcessExecutionPort`** (агент,
   command-ноды, git-операции уже принимают `workingDirectory`).
3. **Исполнение нод.** `RunStepService` итерирует как сейчас; меняется только корень рабочей директории.
   `per-run git-lock` (`runGitLocks`) остаётся, но теперь блокирует операции **внутри своего worktree** —
   разные прогоны больше не конкурируют за одну директорию, поэтому **N прогонов идут параллельно** без
   взаимных блокировок (раньше это было узкое место).
4. **Чекпоинты/реворк (стыковка с B.4).** `pre_attempt_sha` и rollback работают **внутри worktree**:
   `git -C <worktreePath> reset --hard <checkpoint_ref>` откатывает попытку, не задевая другие worktree.
   `keepChanges` — как сейчас. SHA-механизм A.2-совместим без изменений логики.
5. **Гейты/ревью.** diff для гейта строится как `git -C <worktreePath> diff <targetBranch>...HEAD` —
   ревьюер видит ровно вклад прогона. Manual-takeover (A.3) отдаёт человеку путь worktree.
6. **Промоушен.** После прохождения гейтов: `local_merge` (`git merge --no-ff <branch>` в основной репо)
   или PR из ветки прогона. Конфликт → прогон остаётся в ревью, UI показывает «resolve manually».
7. **Завершение/GC.** `git worktree remove <worktreePath>` + периодический `git worktree prune` крон-джобом
   (вешается на существующий `RunScheduleDispatchJob`). Карантин (`AgentWorkspaceQuarantineService`)
   переезжает на «изолировать/не удалять worktree» вместо текущей директории.
8. **Reconciliation после рестарта.** На старте: сверка `git worktree list` ↔ таблица `runs`. Прогоны в
   `RUNNING` без живого процесса (а с ACP — без живой сессии) → `CRASHED` + «recover or discard».
   Это закрывает нынешний пробел «что делать с прогонами после падения backend».

**Мультипроектность здесь получается естественно:** N проектов = N материнских репо; прогоны каждого
проекта — worktree поверх своего репо; портфельный обзор просто агрегирует `runs` по всем проектам.
Глобальный cap (общий на хост) ограничивает суммарную нагрузку.

**Что НЕ меняется:** доменная модель нод/гейтов/артефактов, `RunStepService`-итерация, шаблоны промптов,
аудит. Меняется только «откуда берётся рабочая директория прогона» + добавляется cap + reconciliation + GC.

**Вывод:** переводить **стоит** — это фундамент и для мультипроектности, и для будущего роя (A.4),
и для IDE-takeover (A.3). Риск низкий, изменение контейнеризовано в один порт + сервис; рантайм-логика
(stepping, чекпоинты, гейты) остаётся прежней, меняется лишь корень рабочей директории.

---

## A.3. Manual takeover: человек дорабатывает в IDE и возвращает во флоу

### Реалистичность — высокая, бо́льшая часть деталей у HGD уже есть
Нужные кирпичи присутствуют:
- гейты с git-diff ревью (`GateDiffResult`, `GateApproveCommitService`, `RunGateMode`),
- переходы гейтов (`GateTransitionService`), rework-петля (`ReworkGateCommand`),
- carry-forward артефактов между попытками (`RunArtifactCarryForwardService`),
- диалог агент↔человек на гейте (`GateChatMessageEntity`, `GateAskService`),
- рабочая копия прогона уже лежит на диске.

### Что добавить (план)
1. **Новое состояние/действие гейта** `HUMAN_WORKING` (по образцу MAIster M11b `NeedsInput → HumanWorking`):
   на `human_approval`-гейте кнопка **«Взять в работу в IDE»**.
2. **Отдать путь рабочей копии** (а с A.2 — путь worktree) + бренч прогона. UI показывает
   «откройте `<path>` в IDE / `git checkout <branch>`». Опционально — диплинк `vscode://file/<path>`.
3. **Лиза/лок на время takeover**: пока человек правит, агент по этой ноде не запускается
   (механика `runGitLocks` + статус прогона уже дают основу).
4. **Возврат во флоу**: кнопка **«Готово, вернуть в поток»** → коммитит правки человека
   (переиспользуя `GateApproveCommitService`), помечает downstream-артефакты/ноды **stale**
   (новая логика staleness — см. A.5) и продолжает исполнение `RunStepService` со следующей ноды
   или с ре-валидации.
5. **Аудит**: фиксировать takeover в audit-log (HGD уже логирует действия) — кто, что правил руками.

### Вариант «сейчас»: takeover поверх обычной папки (без git worktree)

**Важно: manual-takeover не требует worktree (A.2) — его можно сделать уже на текущей модели
«директория-на-прогон».** Рабочая копия прогона уже лежит на диске как обычная папка, в ней уже есть `.git`
(агент коммитит туда), а гейты уже строят diff. Значит, минимальная реализация **поверх папки** возможна
сразу:

1. На `human_approval`-гейте — кнопка **«Взять в работу»**, прогон переходит в `HUMAN_WORKING`,
   `per-run git-lock` не даёт агенту стартовать по этой ноде.
2. UI показывает **абсолютный путь папки прогона** (+ опц. диплинк `vscode://file/<path>`); человек
   открывает её в IDE и правит файлы напрямую.
3. Кнопка **«Готово»** → `GateApproveCommitService` коммитит ручные правки в ту же ветку прогона, пишет
   аудит-событие `manual_takeover_returned`, помечает downstream stale (A.5) и возвращает управление
   `RunStepService`.

Разница между двумя вариантами:

| Аспект | Поверх папки (сейчас) | Поверх worktree (с A.2) |
|---|---|---|
| Готовность | **Можно делать сразу** | После A.2 |
| Параллельные takeover'ы | Ограничены (директория-на-прогон) | Естественно изолированы |
| Чистота diff/веток | Зависит от состояния папки | Ветка прогона строго отделена от `targetBranch` |
| GC после правок | Ручной | `git worktree remove`/`prune` |
| Риск задеть чужой прогон | Выше (общий корень) | Ниже (изолированный subtree) |

**Рекомендация:** сделать takeover **в две итерации** — сначала дешёвый вариант «поверх папки» (быстрая
ценность, ровно «human-guided» в действии), затем, после внедрения worktree (A.2), он бесплатно
становится чище и параллельно-безопасным (меняется только «какой путь отдать человеку»).

### Сложность — средняя (вариант «поверх папки» — низкая–средняя)
Доменно это новый переход гейта + флаг staleness + UI-кнопки + diff человеческого коммита.
Структурных ломок нет. Главное проектное решение — **что считать stale** после ручной правки
(консервативно: всё ниже по графу). Это естественно стыкуется с A.5.

**Вывод:** **можно и стоит** — фича дешёвая относительно ценности (ровно «human-guided» в названии
продукта), и закрывает реальный сценарий «агент почти сделал, я доправлю руками за 5 минут».

---

## A.4. Доработка до роя агентов (swarm)

### Где сейчас разрыв
HGD строго **один агент на ноду** и **синхронная пошаговая** итерация (`RunStepService`).
Нет parent/child-прогонов, нет concurrent-исполнения, нет нод `orchestrator`/`consensus`. Это самый
крупный архитектурный разрыв с MAIster.

### Ключевой инсайт: у HGD уже есть прото-рой — это **benchmark**
Benchmark-домен (`BenchmarkCaseEntity`, `BenchmarkRunEntity`, `BenchmarkVerdict`, decision-scores)
**уже умеет запускать несколько вариантов агента на одной задаче и сравнивать их с вердиктом**.
Это, по сути, fan-out + scoring — половина механики роя. MAIster-овский `consensus` лишь *верифицирует план*
несколькими агентами; HGD может пойти дальше — **«scored swarm»: запустить N реальных реализаций и
автоматически выбрать лучшую своим verdict-движком**. Это потенциально *сильнее* консенсуса MAIster.

### План (поэтапно, от дешёвого к дорогому)
| Этап | Что | Опора в текущем коде | Сложность |
|---|---|---|---|
| 1 | Async-исполнение прогонов (пул вместо строго синхронного stepping) + cap (см. A.2) | `RunStepService`, планировщик | Высокая |
| 2 | Sub-runs: parent/child связь прогонов (`parentRunId`) | `RunEntity`, миграция | Средняя |
| 3 | Нода `consensus` (fan-out N агентов → агрегатор) | benchmark-движок как основа агрегации | Высокая |
| 4 | Нода `orchestrator` (динамический fan-out подзадач) | `NodeExecutionRouter` (добавить kind) | Высокая |
| 5 | Авто-выбор лучшего результата через verdict-движок benchmark | `BenchmarkVerdict`, decision-scores | Средняя |

### Как реализовать consensus/judge-ноды (детально)

Это два разных типа нод; judge проще и его стоит делать первым (он же закрывает B.1).

**1. `judge`-нода (AI-верификатор) — дешёвый первый шаг.**
- Новый `NodeKind.JUDGE` + стратегия `JudgeNodeExecutor` (рядом с `AiNodeExecutor`).
- По сути это ai-нода со **специальным промптом-рубрикой** и **обязательным структурированным выходом**:
  `{ verdict: pass|fail|needs_rework, score: 0..1, reasons: [...], findings: [...] }`. У HGD уже есть
  контракт structured-output (B.3) и движок оценки из benchmark (`BenchmarkVerdict`, decision-scores) —
  переиспользуем его как «судью».
- Вход — diff/артефакты предыдущей ноды (через `step.<id>` из B.3). Выход вердикта маршрутизирует граф:
  `on_success` (pass) / `on_rework` (needs_rework, в петлю B.2) / `on_failure` (fail).
- Режим `blocking | advisory` (как у MAIster): blocking реально блокирует переход, advisory только пишет
  метрику/аудит. Это закрывает претензию из B.1 — верификация становится **first-class** и **гарантированной
  на уровне движка**, а не «на совести автора флоу».
- **Не требует роя** — judge работает в обычном последовательном графе. Поэтому это самый дешёвый пункт.

**2. `consensus`-нода (рой + агрегация) — дорогой шаг, нужен async + worktree.**
- Новый `NodeKind.CONSENSUS` + `ConsensusNodeExecutor`, который делает **fan-out**: создаёт N дочерних
  sub-run'ов (`parentRunId`), каждый — со своим worktree (A.2) и своей веткой, по одной и той же задаче,
  но с разными агентами/моделями/seed'ами (берём конфиг прямо из benchmark-механики).
- N сабранов исполняются **параллельно** через пул (этап 1 плана) под общим cap'ом.
- **Агрегатор** собирает результаты и решает по выбранной стратегии:
  - `best-of-N` — judge/verdict-движок оценивает каждый результат, выбирается лучший diff (это «scored
    swarm» — сильнее, чем consensus-голосование MAIster, который верифицирует лишь *план*);
  - `vote` — голосование по совпадению решений;
  - `merge` — синтез (сложно, фаза позже).
- Выбранный результат «промотируется» в ветку родительского прогона; остальные worktree — GC.
- Аудит фиксирует все N попыток и обоснование выбора (предсказуемость по B.7 сохраняется).

**Порядок:** `judge` (последовательно, дёшево, закрывает B.1) → затем `consensus` (после async+worktree).
Обе ноды добавляются через существующий `NodeExecutionRouter` (диспетчеризация по `node.kind`) — новых
структурных швов не нужно, только новые стратегии-исполнители.

### Сложность — высокая (это смена модели исполнения)
Главное — переход от синхронного stepping к управляемо-конкурентному (пул + cap + worktree из A.2 как
изоляция параллельных веток). Без worktree (A.2) рой нежизнеспособен — это зависимость.
**Но `judge`-нода — исключение:** она последовательна и реализуема **без** async/worktree, поэтому её можно
выпустить первой и сразу закрыть разрыв по верификации (B.1).

**Вывод:** **можно**, но это самая дорогая из пяти доработок. **Стоит** делать поэтапно и **строить на
benchmark-движке** — тогда HGD получит не «ещё один consensus», а дифференцирующую фичу «рой с
автоматическим выбором лучшей реализации по объективному вердикту». Предпосылка — сначала A.2 (worktree)
и cap конкурентности.

---

## A.5. Стоит ли дорабатывать работу с артефактами и как

### Что у HGD уже есть (сильнее, чем кажется на первый взгляд)
Артефактный слой HGD заметно богаче «просто файлов»:
- версии (`ArtifactVersionEntity`), `ArtifactKind` / `ArtifactScope` / `ArtifactType`,
- материализация (`ArtifactMaterializer`, `ArtifactPathResolver`),
- **валидация произведённых артефактов** (`ProducedArtifactValidationStrategy`,
  `ProducedArtifactValidationStrategySelector`, `ProducedArtifactValidationMode`),
- **carry-forward между попытками** (`RunArtifactCarryForwardService`), `AttemptArtifactPolicy`,
- редактируемые human-input артефакты (`HumanInputEditableArtifact`, `HumanInputArtifactResolver`).

То есть «produced-output enforcement», за которое MAIster получает балл, у HGD **частично уже есть**.

### Чего не хватает против MAIster
1. **Validity-FSM артефакта** (`valid → stale → invalidated`) и **propagation staleness**: когда нода
   перевыполняется или человек правит руками (A.3), нижестоящие артефакты должны автоматически
   помечаться устаревшими.
2. **Evidence-граф**: явные связи «артефакт ↔ гейт/нода, которая его требует/произвела» — чтобы знать,
   что инвалидируется при изменении.
3. **Readiness-гейт перед промоушеном**: единая проверка «все обязательные артефакты present+valid И все
   blocking-гейты пройдены» до публикации (`RunPublishService` — естественная точка вставки).

### План
1. Добавить `ArtifactValidity` (enum + поле + миграция `066`) и сервис staleness-propagation по графу флоу.
2. Завязать staleness на rework и на manual-takeover (A.3): правка → downstream stale.
3. Ввести `readiness`-проверку в `RunPublishService`: блокировать публикацию, пока есть невалидные
   обязательные артефакты или непройденные blocking-гейты; показать «readiness summary» в UI
   (`DeltaSummary.jsx`/новый блок) — прямой аналог MAIster readiness.

### Сложность — средняя; ценность — высокая
Фундамент есть, нужна надстройка (validity + readiness), а не переписывание.

**Вывод:** **стоит** — это превращает «у нас есть артефакты» в доказуемое «AI сделал правильно, можно
публиковать», что прямо отвечает на JTBD продукта и закрывает заметный разрыв с MAIster малой кровью.

---

## Финал-1. Ключевые идеи из MAIster для усиления HGD (по приоритету)

| # | Идея из MAIster | Выгода для HGD | Стоимость | Зависит от |
|---|---|---|---|---|
| 1 | **Git worktree + cap конкурентности + reconciliation** (A.2) | Изоляция, параллелизм, надёжность после рестарта | Низкая–средняя | — |
| 2 | **Readiness-гейт + validity/staleness артефактов** (A.5) | Доказуемая готовность к промоушену | Средняя | — |
| 3 | **Manual takeover в IDE** (A.3) | Закрывает ядро «human-guided» | Средняя | A.2 |
| 4 | **ACP-стратегия (единая для всех 4 агентов)** (A.1) | Стриминг + live-permission HITL | Средняя–высокая | — |
| 5 | **Capability/guardrail-безопасность** (read-only enforcement, materialization) | Доверие к автономному агенту | Средняя | — |
| 6 | **Граф-движок с consensus/judge-нодами** | Выразительность флоу | Средняя | — |
| 7 | **Scored swarm на базе benchmark** (A.4) | Дифференцирующая мультиагентность | Высокая | A.2, cap |
| 8 | **MCP-фасад** (управление платформой из агентов) | Интеграции, HITL-over-MCP | Средняя | — |
| 9 | **Мультипроектный портфель** (portfolio home, «Needs you (N)») | Масштаб на N проектов | Средняя | A.2 |
| 10 | **Domain-event outbox / шина** | Триггеры, расширяемость | Средняя | — |

**Минимальный высокоэффективный набор (порядок внедрения):** A.2 (worktree+cap) → A.5 (readiness) →
A.3 (takeover) → A.1 (ACP, единый для всех 4 агентов). Это закрывает 4 из 6 крупнейших разрывов при
умеренной стоимости и без слома гексагональной архитектуры.

> ### Примечание: как реализовать Domain-event outbox / шину в HGD
>
> **Зачем.** Сейчас триггеры/вебхуки HGD точечные, а сайд-эффекты (уведомления, вебхуки, будущие
> агент-триггеры) рискуют рассинхронизироваться с доменными изменениями («запись прошла, уведомление
> потерялось»). Outbox-паттерн гарантирует: **событие фиксируется в той же транзакции, что и доменное
> изменение** → доставка at-least-once, без потерь.
>
> **Как (поверх текущего стека JPA/PostgreSQL/Liquibase):**
> 1. **Таблица `domain_events`** (миграция `06x`): `id (xid8/uuid)`, `type` (taxonomy: `run.terminal`,
>    `gate.failed`, `task.created`, …), `aggregate_type`, `aggregate_id`, `payload jsonb`, `actor_type`,
>    `actor_id`, `occurred_at`, `processed_at`. Append-only.
> 2. **Запись в той же транзакции.** В доменных сервисах (например `RunLifecycleService`,
>    `GateDecisionService`) при изменении состояния писать строку в `domain_events` **внутри того же
>    `@Transactional`** — у HGD уже есть `AuditTxService` как образец транзакционной записи фактов; outbox
>    делается тем же приёмом (можно даже расширить аудит-механизм, а не плодить новый).
> 3. **Диспетчер (relay).** Шедулер-джоб (вешается на существующий `RunScheduleDispatchJob`-клок)
>    периодически выбирает необработанные события (`processed_at IS NULL`), доставляет консьюмерам и
>    помечает обработанными. Для конкурентной безопасности — `SELECT … FOR UPDATE SKIP LOCKED` (PostgreSQL),
>    либо per-consumer курсор (`last_processed_id`) для нескольких независимых подписчиков.
> 4. **Консьюмеры как порты.** Интерфейс `DomainEventConsumer` (порт `port/out`), реализации:
>    `OutboundWebhookConsumer` (уже есть инфраструктура вебхуков — `OutboundHookEntity`), будущие
>    `AgentTriggerConsumer`, `NotificationConsumer`. Идемпотентность — по `event.id` на стороне консьюмера
>    (at-least-once → консьюмер должен переживать повтор).
> 5. **Гарантии.** Доставка at-least-once (не exactly-once) — это норма для outbox; консьюмеры обязаны быть
>    идемпотентны. Очистка обработанных событий старше N дней — тем же крон-GC.
>
> **Стоимость — средняя**, ломок архитектуры нет: одна таблица + запись в существующих транзакциях +
> один джоб на существующем шедулере + порт консьюмера. Это разблокирует событийные триггеры для роя (A.4),
> уведомлений и интеграций — и приближает HGD к расширяемости MAIster, не копируя его сложность.

## Финал-2. Что сделать в HGD, чтобы он превосходил MAIster

Не пытаться «догнать по ширине» — а **усилить то, где MAIster слаб или отсутствует**, превратив это в
несущую ценность. Ниже каждое предложение — с конкретным примером, *почему* оно даёт преимущество.

---

#### 1. Стать эталоном оценки агентов (benchmark-first)
**Суть.** У MAIster A/B-benchmark — Phase 2 (не построен). У HGD он **готов**. Развить его в
**continuous evaluation**: регрессионный набор реальных задач, по которому регулярно прогоняются разные
агенты/модели/версии флоу; leaderboard и тренды качества во времени.

**Пример, почему круче.** Вышла новая модель (например, обновился Claude или GLM). В MAIster вы
переключите раннер и будете *надеяться*, что стало лучше. В HGD вы **прогоните её на своём наборе из 50
типовых задач** и увидите: «pass-rate 82% → 88%, но на задачах с миграциями БД упал с 90% до 71%». Это
**решение на данных, а не на вере**. Для команды/заказчика это превращает «мы используем ИИ» в «мы
измеряем и доказываем качество ИИ на наших задачах» — это защищаемый ров, которого у MAIster нет.

#### 2. Scored swarm вместо consensus (A.4)
**Суть.** MAIster-овский `consensus` *верифицирует план* (несколько агентов голосуют, что план разумный).
HGD на своём verdict-движке может пойти дальше: **запустить N реальных реализаций задачи и авто-выбрать
лучшую** по объективному вердикту.

**Пример, почему круче.** Задача «исправить флэки-тест». MAIster-consensus: 3 агента согласятся, что
*план* «найти гонку и добавить синхронизацию» хорош — но реализацию делает один агент, и она может
провалиться. Scored swarm HGD: 3 агента **реально чинят** тест в 3 изолированных worktree, каждый прогон
оценивается (тест зелёный? diff минимальный? нет регрессий?), и система **выбирает фактически работающую
реализацию**, а не одобренную идею. Голосование о плане ≠ доказанный результат — HGD выбирает по
результату.

#### 3. Cost/quality-роутинг (benchmark → выбор модели)
**Суть.** Связать вердикты benchmark с маршрутизацией: для каждого *класса задач* автоматически выбирать
**самую дешёвую модель, которая стабильно проходит ваш benchmark**. MAIster роутит провайдеров, но не
оптимизирует «цена ↔ доказанное качество».

**Пример, почему круче.** Benchmark показал: на задачах «обновить документацию» дешёвая локальная Qwen
даёт pass-rate 94% — незачем жечь дорогой Claude. А на «рефакторинг с изменением API» Qwen — 40%, нужен
Claude. HGD **автоматически роутит**: документация → Qwen (дёшево), сложный рефакторинг → Claude. Экономия
бюджета **без потери качества**, и это обосновано цифрами. MAIster выберет модель по конфигу/правилу, а
не по доказанному на ваших данных соотношению цена/качество.

#### 4. RU-суверенность как рынок
**Суть.** GigaCode + Qwen + on-prem Spring-деплой + отсутствие облачной привязки = российский
enterprise/госсегмент, который MAIster (Claude/Codex-центричный, без GigaCode, дизайн под облако) **не
обслуживает в принципе**.

**Пример, почему круче.** Банк/госкомпания в закрытом контуре не может отправлять код в Anthropic/OpenAI.
MAIster здесь нерелевантен. HGD с GigaCode/Qwen в собственном контуре, без внешних вызовов, с полным
аудитом — **единственный применимый вариант**. Это не «догоняем MAIster», а **ортогональный рынок**, где
у MAIster нет продукта вообще. Плюс благодаря (1) можно доказать заказчику качество отечественных моделей
на его задачах.

#### 5. Governance/комплаенс каталога
**Суть.** У HGD уже зрелый publication-pipeline с immutability и fork/scope — развить в полноценный
governance-слой: аппрувы публикаций правил/скиллов, аудит изменений, подпись версий, кто-что-когда менял.

**Пример, почему круче.** Регулятор/внутренний аудит спрашивает: «по каким правилам ИИ менял код в этом
релизе и кто их утвердил?». В HGD: каждый Rule/Skill — версия с immutable-историей, аппрувом и подписью;
каждый прогон ссылается на точные версии правил + хеш промпта (B.5/B.7). **Полная воспроизводимая цепочка
ответственности.** MAIster про governance каталога думает слабее (фокус на динамике/рое), а для
enterprise это часто важнее, чем мультиагентность.

#### 6. Простота эксплуатации как преимущество
**Суть.** MAIster требует web + отдельный supervisor-демон + ACP-адаптеры + опц. CCR-роутер — несколько
движущихся частей. HGD — один Spring-артефакт + SPA + БД.

**Пример, почему круче.** Внедрение в закрытый контур силами одного DevOps: MAIster — это разворачивание и
сопровождение 3–4 взаимодействующих сервисов; HGD — один jar + Postgres. Меньше точек отказа, проще
сертификация и сопровождение. **Поэтому ACP (A.1) вводить аккуратно** — единый адаптер для всех агентов,
но supervisor-компонент держать опциональным/встроенным, чтобы не потерять «один артефакт» как
преимущество on-prem.

---

**Итоговая стратегия:** HGD не должен становиться «вторым MAIster». Его путь к превосходству —
**benchmark-driven, scored-swarm, cost/quality-оптимизация и RU-суверенный on-prem**, подкреплённые
заимствованием из MAIster только инфраструктурного фундамента (worktree, readiness, takeover, опц. ACP),
без потери своей простоты деплоя и уникальных преимуществ (benchmark, GigaCode).

---

# Приложение B. Детальное сравнение по механике исполнения

> Семь прикладных вопросов о «внутренностях» движков. Для каждого: как сделано в HGD (со ссылками на
> код), как в MAIster, кто сильнее и почему, рекомендация. Здесь несколько **неожиданных перевесов в
> пользу HGD** — отмечены отдельно.

### Сводная таблица (под-оси механики, шкала 0–5)

| # | Под-ось | HGD | MAIster | Кто сильнее |
|---|---------|-----|---------|-------------|
| B.1 | Гарантии графа и верификация результата нод | 4.0 | 4.5 | MAIster (по «из коробки», см. пояснение) |
| B.2 | Циклы в графе / обучение на реворках и ревью | 4.0 | 4.5 | MAIster (немного) |
| B.3 | Runtime-переменные (нода управляет результатом другой) | **4.5** | **3.0** | **HGD** |
| B.4 | Корректность чекпоинтов для отката при реворке | **4.5** | 4.0 | **HGD** |
| B.5 | Инструкции нод / контроль над промптом | **4.5** | 3.5 | **HGD** (по контролю) |
| B.6 | Контекст «сбоку» (за рамками одного репозитория) | 2.5 | 3.5 | MAIster |
| B.7 | Аудит и предсказуемость | 4.5 | 4.5 | Паритет (разные грани) |

---

## B.1. Гарантии работы графа и верификация результатов нод

**HGD.** Граф = ноды + именованные переходы-хендлеры: `on_success`, `on_failure`, `on_approve`,
`on_rework`, `on_submit`, плюс кастомные `on_*` ([NodeModel.java](../backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java)).
Гарантии исполнения:
- **Верификация произведённого результата** — `ProducedArtifactValidationStrategy` со стратегиями
  `StrictChangedGlobValidationStrategy` / `RunReworkKeepChangedExplicitValidationStrategy`: проверяет, что
  нода реально создала ожидаемые файлы/изменения (а не «сделала вид»).
- **Command-ноды** дают exit-code (`CommandResult`) как объективный сигнал успеха/провала.
- **Гейты** (`RunGateOrchestrationService`, `GateKind`, `RunGateMode.REQUIRE_ALL_GATES`) — человеческая
  верификация с git-diff; есть авто-skip-режим.
- **Ограничители** от зацикливания: `max_failure_transitions` (нода) и `max_loop_count` (хендлер).

**MAIster.** Шесть **типов гейтов**, в т.ч. отсутствующие у HGD: `ai_judgment` (**AI-судья
автоматически верифицирует результат**), `artifact_required`, `external_check`, `skill_check`,
`command_check`, `human_review` — каждый `blocking | advisory`. Плюс типизированные артефакты с
presence-enforcement (отсутствие обязательного → ошибка `PRECONDITION`) и **readiness-гейт** перед
промоушеном. Гейты реально блокируют граф (а legacy-guard'ы — только метрики).

**Почему разрыв небольшой (пояснение к оценке).** Замечание справедливо: **HGD технически может сделать
AI-ноду-верификатор уже сейчас** — обычная `ai`-нода с промптом-рубрикой и structured-output (B.3),
маршрутизирующая граф через `on_success/on_rework/on_failure`. По **возможности** верификации разрыва
почти нет. Разница — в **трёх вещах «из коробки», а не в способности**:

1. **First-class vs «соберите сами».** У MAIster `ai_judgment` — типизированный гейт; движок **гарантирует**,
   что он блокирует переход. У HGD то же достигается ручной разводкой нод/переходов — это работает, но
   корректность на **совести автора флоу** (можно случайно смаршрутизировать мимо проверки).
2. **`blocking | advisory` как декларативный атрибут.** У MAIster это свойство гейта; у HGD «advisory»
   пришлось бы эмулировать ветвлением.
3. **Readiness-агрегация + presence-контракт артефактов.** MAIster перед промоушеном **автоматически**
   проверяет, что все blocking-гейты пройдены и обязательные артефакты present+valid. У HGD такой
   агрегированной проверки нет — её нужно собирать вручную.

То есть это разрыв **«формализованных гарантий из коробки»**, а не «HGD не умеет верифицировать».
Поэтому оценка скорректирована: **HGD 4.0 / MAIster 4.5** (а не 3.5/5.0). Как только HGD добавит
`GateKind.AI_JUDGMENT` + readiness-агрегацию (ниже), разрыв закрывается практически полностью.

**Рекомендация HGD:** добавить `GateKind.AI_JUDGMENT` / `JudgeNodeExecutor` (детальный план — в A.4,
«Как реализовать consensus/judge-ноды») с атрибутом `blocking|advisory`, переиспользуя benchmark-verdict-
движок как «судью», + readiness-агрегацию и presence-контракт обязательных артефактов перед публикацией
(A.5). Это превращает «можно собрать» в «гарантировано движком» — и устраняет остаток разрыва.

## B.2. Циклы в графе и обучение на реворках/ревью

**HGD.** Циклы **есть и ограничены**: `on_rework`-переход может вести на более раннюю `ai`/`command`-ноду
(`RevisitOrchestrationService.revisit()`), бюджет петли — `max_loop_count`. Обратная связь в следующую
попытку: rework-инструкция (миграция `020-runtime-rework-instruction`) — комментарии ревьюера попадают в
промпт следующей попытки; `ReworkSessionPolicy` решает, **сбрасывать или сохранять сессию агента** между
попытками (важно для контекстного «дообучения внутри прогона»).

**MAIster.** Bounded `rework`-петли в графе, review-driven rework, плюс **staleness-граф** (перевыполнение
ноды помечает нижестоящие артефакты устаревшими) — это аккуратнее моделирует «что переделать».

**Важно про «самообучение»:** *кросс-прогонного* обучения (агент учится на реворках прошлых задач,
накапливает project-memory) **нет ни у кого**. У MAIster это явный backlog (`docs/pv/improvement-roadmap.md`
— self-improvement loop, project memory — *не построено*). У HGD — тоже нет. Внутри одного прогона оба
делают review→rework-петлю.

**Кто сильнее: MAIster (немного)** — за счёт staleness-графа. По самой петле rework — паритет.

**Рекомендация HGD:** (1) добавить staleness-propagation; (2) реальный дифференциатор — связать
benchmark с каталогом: автоматически предлагать обновление Rules/Skills на основе повторяющихся реворков
(«агент часто ошибается в X → добавить правило»). Это и есть «самообучение», которого нет у MAIster.

#### Что такое staleness-propagation и как её сделать (детально)

**Проблема, которую она решает.** Граф флоу — это цепочка зависимостей: нода *plan* → *implement* →
*test* → *review*. Когда из-за реворка или ручной правки (A.3) **переисполняется ранняя нода**, всё, что
было построено **после неё на старом результате, становится недостоверным**. Без явного механизма система
этого «не знает»: гейт может показывать старый diff, downstream-артефакты — старые данные, а промоушен
выпустит несогласованный результат. Сейчас у HGD этой пометки нет — staleness вычисляется неявно/никак.

**Модель.** Ввести у артефакта/нод-исполнения состояние валидности:
`VALID → STALE → (revalidate → VALID | invalidate → INVALID)`
(`ArtifactValidity` enum + поле в `ArtifactVersionEntity`/`NodeExecutionEntity`, миграция `06x`).

**Алгоритм распространения (когда нода N переисполнена или правлена руками):**
1. Берём граф флоу (зависимости уже есть в `FlowModel`/переходах) и вычисляем **всех потомков N** по рёбрам
   (down-stream замыкание).
2. Все артефакты, **произведённые потомками** (`step.<id>`-выходы, файлы-артефакты), переводим `VALID → STALE`.
3. Нод-исполнения потомков помечаем `stale=true` → их прошлые `SUCCEEDED`-результаты больше **не считаются
   валидным контекстом** для `StepContextResolver` (B.3): downstream-нода, ссылающаяся на `${step.X.…}`
   устаревшего предка, должна быть переисполнена, а не читать протухшие данные.
4. **Гейты** над stale-нодами сбрасываются из «пройдено» в «требует повторного решения» (нельзя
   аппрувнуть результат, под которым изменился фундамент).
5. **Readiness/промоушен** (A.5, B.1): публикация **блокируется**, пока есть STALE-артефакты на пути к цели.

**Где зацепить в коде HGD (точки внедрения):**
- `RevisitOrchestrationService.revisit()` — после отката/перезапуска вызвать `StalenessPropagationService`.
- Manual-takeover «Готово» (A.3) — тот же вызов после коммита ручных правок.
- `StepContextResolver` — игнорировать summary нод с `stale=true` (или требовать revalidate).
- `RunGateOrchestrationService` — сбрасывать решения гейтов над stale-узлами.
- `RunPublishService` — readiness-проверка «нет STALE на пути к цели» перед промоушеном.

**Политика «насколько агрессивно».** Консервативно — помечать stale **весь downstream** (просто и
безопасно). Точнее — только потомков, **реально зависящих** от изменившегося выхода (по факту ссылок
`${step.N.…}` или пересечению путей-артефактов) — меньше лишних переисполнений, но сложнее. Рекомендуется
начать с консервативного варианта, затем уточнять по графу зависимостей.

**Стоимость — средняя.** Это enum + поле + один сервис обхода графа + 4–5 точек вызова. Архитектурных
ломок нет; механизм одновременно усиливает B.1 (readiness), B.4 (корректность реворка) и A.3 (takeover).

## B.3. Runtime-переменные: нода управляет результатом другой ⭐ перевес HGD

**HGD.** Полноценная система передачи структурированных данных между нодами:
- каждая нода может эмитить **структурный summary** (секция structured-output в промпте →
  `NodeExecutionEntity.stepSummaryJson`);
- `StepContextResolver` ([StepContextResolver.java](../backend/src/main/java/ru/hgd/sdlc/application/execution/service/StepContextResolver.java))
  собирает контекст `{ step.<nodeId>.<поле>, run.*, env.* }` из **распарсенных** summary успешных нод;
- `InstructionTemplateRenderer` ([InstructionTemplateRenderer.java](../backend/src/main/java/ru/hgd/sdlc/application/execution/service/InstructionTemplateRenderer.java))
  на **FreeMarker** рендерит инструкцию ноды по этому контексту, с жёсткими ошибками на неразрешённую
  переменную (`TEMPLATE_VAR_UNRESOLVED`) — то есть нода B может ссылаться на `${step.A.someField}`.

**MAIster.** Mustache-интерполяция, **но** по собственной документации: «structured agent/cli `vars` are
**not yet populated** (P1 roadmap); `{{ steps.<id>.output }}` carries **stdout text** today, only `human`
nodes emit structured vars». То есть из agent/cli-нод доступен только сырой stdout-текст, а структурные
переменные ещё не реализованы.

**Кто сильнее: HGD.** Здесь HGD **впереди**: распарсенный structured-output из любой ноды доступен
downstream как типизированные поля, с валидацией неразрешённых переменных. У MAIster это пока roadmap.

**Рекомендация HGD:** сохранить и развить — это сильная сторона; задокументировать контракт
structured-output как явную фичу (схема summary на ноду).

## B.4. Корректность чекпоинтов для отката при реворке/повторном запросе ⭐ перевес HGD

**HGD.** Чекпоинт = **git-SHA рабочего пространства**. При revisit:
`RevisitOrchestrationService` фиксирует `pre_attempt_sha`, `RevisitWorkspaceService`/`CheckpointService`
**откатывают рабочую копию к `checkpoint_ref`** до повторного запуска ноды; аудит пишет
`workspace_rollback_applied` / `revisit_requested`. Флаг `keepChanges` (в `HandlerConfig`) позволяет
выбрать «откатить» или «сохранить наработки» при реворке; попытки нумеруются (`attemptNo`). Это
**точный, воспроизводимый откус до состояния перед попыткой**.

**MAIster.** «Checkpoint/resume» у MAIster — про **восстановление ACP-сессии** (`NeedsInputIdle →
session/resume`, разговор агента), а не про SHA-откат рабочей копии на реворк. Управление кодом при
реворке — через worktree + staleness, без явного «вернуть файлы к pre-attempt SHA».

**Кто сильнее: HGD** — именно для сценария «откатить изменения и перезапросить ноду». У HGD это
git-точно; у MAIster чекпоинт служит другой цели (продолжение диалога).

**Рекомендация HGD:** сохранить; при переходе на worktree (A.2) переиспользовать тот же SHA-механизм
поверх worktree-веток (комбинируется без конфликта).

## B.5. Инструкции нод и контроль над промптом ⭐ перевес HGD (по контролю)

**HGD.** Платформа **владеет структурой промпта**:
`AgentPromptBuilder` собирает промпт из фиксированного шаблона `runtime/prompt-template.md` с
детерминированными секциями: system-intro, workflow-progress, task, inputs, **expected-outputs**,
**structured-output-контракт**, footer со **skills**; тексты двуязычные (`prompt-texts.en/ru.yaml`).
Инструкция ноды — FreeMarker-шаблон (B.3). Rules/Skills подмешиваются из каталога
(`CatalogContentResolver`). **Финальный промпт хешируется (sha256)** → воспроизводимость и аудит
(`AgentPromptPackage(... ChecksumUtil.sha256(prompt))`).

**MAIster.** Промпт в основном — поле `prompt:` шага флоу (например `"/aif-plan {{ task.prompt }}"`),
опирается на собственные skills/slash-команды агента и **capability-materialization** (per-session
инъекция skills + MCP-серверов). Гибко и «пакетно-авторски», но структуру промпта во многом задаёт
автор флоу-пакета и сам агент.

**Кто сильнее — зависит от цели:**
- **Контроль / воспроизводимость / аудит промпта → HGD** (фиксированный контракт + checksum + детерминизм).
- **Гибкость / богатство контекста на сессию → MAIster** (MCP + materialized capabilities).

Поскольку вопрос — про *контроль над промптом*, **здесь сильнее HGD**.

**Рекомендация HGD:** не терять детерминизм/checksum при добавлении ACP; гибкость добрать точечно —
позволить ноде декларировать дополнительные skills/контекст, оставив платформенный каркас и хеш.

## B.6. Контекст «сбоку»: задачи за рамками одного репозитория (контекст организации)

**HGD.** Механизм организационного контекста — **каталог Rules/Skills** (`CatalogContentResolver`
подмешивает их в промпт): переиспользуемые между репозиториями политики/знания, с publication-pipeline и
версионированием. Но это именно rules/skills; нет доступа к **внешним системам/другим репозиториям/живым
данным** (нет MCP, нет multi-repo workspace, нет инъекции произвольного «org-context»-документа).

**MAIster.** `.mcp.json` (github, filesystem, postgres, chrome-devtools, playwright) + per-session
**materialized mcpServers** — агент может тянуть контекст из внешних систем; MCP-фасад платформы. Но сам
прогон тоже привязан к одному worktree/репозиторию; кросс-репозиторный контекст идёт через MCP, не через
второй рабочий репозиторий.

**Кто сильнее: MAIster** — за счёт MCP как канала к внешним/живым данным. У HGD сильнее «статический»
org-контекст (политики/скиллы), у MAIster — «динамический» (внешние системы).

**Рекомендация HGD (как добавить контекст сбоку):**
1. **`organization_context` в каталоге** — новая сущность (knowledge/policy-документы), подмешиваемая в
   промпт через `CatalogContentResolver` рядом с rules/skills (дёшево, в духе текущей архитектуры).
2. **Read-only вторичные репозитории**: разрешить ноде монтировать дополнительные репо в режиме чтения
   (расширение `WorkspacePort`/worktree из A.2) — для задач, которым нужен код соседнего сервиса.
3. **MCP-стратегия** (опц., совместно с ACP из A.1) — канал к внешним системам (Jira/Confluence/БД).
   Порядок по стоимости: (1) дёшево и сразу, (2) средне, (3) вместе с ACP.

## B.7. Аудит и предсказуемость

**HGD.** Сильная сторона. Полный DB-аудит: `AuditEventEntity` + `AuditTxService`, события на каждое
действие (`revisit_requested`, `workspace_rollback_applied`, решения гейтов, `gate_auto_skipped`),
запросный слой (`AuditQueryResult`) и UI (`AuditRuntime`/`AuditAgent`/`AuditReview`). **Предсказуемость**
обеспечивается детерминизмом: фиксированный шаблон промпта + **sha256-checksum промпта** + детерминированный
FreeMarker-рендер + immutable опубликованный каталог + snapshot-regression тесты. Исполнение — batch,
пошаговое, легко воспроизводимое.

**MAIster.** Аудит широкий: **append-only `domain_events`** (в той же транзакции, что доменная запись),
`run.events.jsonl`, `cost.jsonl`, идентичность актора (`agent:<id>`). Но исполнение более динамичное
(ACP-стриминг, мультиагентность, live-permission) → при прочих равных **менее детерминированно/предсказуемо**,
чем batch-модель HGD.

**Кто сильнее: паритет, но разные грани.**
- **Предсказуемость/воспроизводимость → HGD** (детерминизм + checksum + batch + immutable catalog).
- **Широта аудита/событийность → MAIster** (event-bus, cost-tracking, actor-identity).

**Рекомендация HGD:** сохранить детерминизм как УТП (особенно ценно для регулируемого/enterprise-сегмента);
из MAIster заимствовать **domain-event outbox** (Финал-1, п.10) для событийной расширяемости — без потери
предсказуемого ядра.

---

### Итог приложения B

По «внутренней механике» картина **не такая односторонняя**, как по общему охвату:
- **MAIster сильнее** там, где нужна формальная верификация (AI-судья, presence-контракт артефактов,
  readiness) и динамический внешний контекст (MCP).
- **HGD сильнее** в **runtime-переменных (B.3)**, **корректности чекпоинт-отката при реворке (B.4)** и
  **контроле/воспроизводимости промпта (B.5)**, и **на равных по аудиту (B.7)** — причём именно по
  *предсказуемости* HGD впереди.

Это усиливает вывод Финала-2: HGD стоит развивать как **детерминированную, аудируемую, воспроизводимую**
платформу (enterprise/регулируемый сегмент), добирая из MAIster формальную верификацию (AI-судья +
readiness) и каналы внешнего контекста (org-context + опц. MCP), не жертвуя своими сильными сторонами.
