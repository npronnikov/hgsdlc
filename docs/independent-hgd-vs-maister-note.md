# Независимая сравнительная записка: HGD vs MAIster

> Дата: 2026-06-27
> Основа: прямое чтение кода HGD в этом репозитории и кода MAIster в [mAIster/](/Users/nick/IdeaProjects/human-guided-development/mAIster/), без опоры на уже существующий документ сравнения.

---

## 1. Короткий вывод

Если смотреть **именно на код**, а не на формулировки в документации, то картина такая:

- **HGD** — это не «узкий прототип», а уже достаточно зрелый **single-product control plane** с сильным runtime-ядром, строгой архитектурной дисциплиной, хорошим audit-trail, понятной role-based governance-моделью и реально рабочим benchmark-доменом.
- **MAIster** — это уже не просто приложение «вокруг запусков run», а **platform-grade control plane**, где модель мира существенно шире: проекты, участники, задачи, workspaces, события, политики исполнения, ACP runners, workbench lifecycle, MCP, review threads, schedules и orchestration.

Мой независимый вывод:

- Если критерий — **ширина платформы и стратегическая модель развития**, то **MAIster заметно сильнее**.
- Если критерий — **собранность, предсказуемость и дисциплина исполнения для одного продукта / одной команды**, то **HGD выглядит сильнее, чем может показаться по верхнеуровневому сравнению**.
- Если критерий — **какой проект проще держать и развивать как надёжный enterprise workflow engine**, то **HGD проще и цельнее**.
- Если критерий — **какой проект уже ближе к настоящему multi-project agent control plane**, то это **MAIster**.

---

## 2. Что видно по HGD

### 2.1. HGD реально силён в архитектурной дисциплине

В HGD гексагональная структура не декоративная. Она реально проверяется тестом [ArchitectureTest.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/test/java/ru/hgd/sdlc/ArchitectureTest.java:1):

- `domain` не зависит от Spring/Jackson/outer layers;
- `application` не зависит от `adapters`, `bootstrap`, `jakarta.persistence`, `spring.web`;
- REST-контроллеры не должны зависеть от persistence-адаптеров;
- legacy-пакеты явно запрещены.

Это важный сигнал: HGD проектировался как система с контролируемыми границами, а не как быстро сросшийся монолит.

### 2.2. Runtime HGD уже зрелый

Ключевой узел — [RunLifecycleService.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java:1).

По коду видно, что там уже есть:

- валидация запуска run;
- проверка статуса проекта и flow;
- env-var gating через `AiInstructionEnvVarScanner`;
- branch normalization;
- режимы `aiSessionMode`, `publishMode`, `gateMode`, `prCommitStrategy`;
- запрет части конфликтующих запусков;
- инициализация workspace;
- регистрация outbound hooks;
- завязка на publish pipeline и revisit workspace.

Это не «обвязка вокруг subprocess». Это уже полноценный runtime orchestration service для продуктового сценария.

### 2.3. HGD силён в audit / explainability

В HGD один из самых сильных слоёв — аудит исполнения. Это видно в [AuditTxService.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/AuditTxService.java:1):

- append-only audit events;
- последовательность `sequence_no` в рамках run;
- отдельная запись версий артефактов;
- логирование ключевых событий runtime с payload;
- единая модель traceability для дальнейшего forensic-разбора.

И это не только backend-модель: в HGD есть отдельные audit-поверхности в UI (`AuditRuntime`, `AuditAgent`, `AuditReview`), а не просто скрытая таблица для отладки.

### 2.4. HGD уже достаточно силён в auth/governance

`SecurityConfig` и auth-сервис показывают, что HGD не ограничивается формой логина:

- stateless token auth;
- API-key auth для внешних операций;
- `@EnableMethodSecurity`;
- выделенный auth-path для внешних API;
- роли и project-scoped API keys;
- session TTL и отключение disabled-user логина.

См. [SecurityConfig.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/bootstrap/SecurityConfig.java:1) и [AuthService.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/auth/AuthService.java:1).

Это не full-blown policy engine, но это уже рабочая enterprise-governance база.

### 2.5. У HGD есть реальная и важная дифференциация: benchmark

Benchmark в HGD — не side-script и не future-phase. Это полноценный домен с отдельным контроллером, кейсами, запусками, verdict, rerun и file comparison. См. [BenchmarkController.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkController.java:1).

На практике это очень сильная продуктовая особенность, потому что benchmark:

- даёт измеримость качества агентов;
- превращает обсуждение «какой агент лучше» в операционную процедуру;
- поддерживает управляемую эволюцию runtime-стека.

---

## 3. Что видно по MAIster

### 3.1. Почему MAIster выглядит как система из bounded contexts, а не как “web app around runs”

По коду видно, что MAIster разложен на несколько самостоятельных продуктовых контекстов:

- `flows`
- `runs`
- `workbench-lifecycle`
- `authz`
- `project-members`
- `domain-events`
- `review-comments`
- `scheduler`
- `mcp`
- `agents`

Это видно уже на уровне модульной структуры в [mAIster/web/lib/](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/), [mAIster/supervisor/src/](/Users/nick/IdeaProjects/human-guided-development/mAIster/supervisor/src/) и [mAIster/mcp/src/](/Users/nick/IdeaProjects/human-guided-development/mAIster/mcp/src/).

Почему это важно:

- В “обычном” приложении вокруг запусков почти всё тяготеет к одному толстому `RunService`.
- В MAIster run — только один из доменов.
- Вокруг него уже существуют отдельные и самостоятельные модели: права доступа, участие людей, жизненный цикл workspace, интеграции, события, политики, социальный слой.

То есть MAIster проектируется не как «запустить агент и показать результат», а как **операционная среда для работы с агентами и их результатами**.

### 3.2. Launch/runtime слой у MAIster намного богаче HGD

Это очень хорошо видно в [runs.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/services/runs.ts:1).

Там в одном слое запуска и инициализации run присутствуют вещи, которых в HGD либо нет, либо они существенно слабее:

- `capability resolution`
- `runner resolution`
- `execution policy`
- `budget policy`
- `flow role validation`
- `supervisor health`
- `worktree materialization`
- `delivery policy`
- `launchability checks`
- `relation blockers`
- `task activity`

Почему это принципиально:

- HGD в первую очередь решает: **“можно ли запустить flow в этом проекте и провести его через runtime?”**
- MAIster решает более широкий вопрос: **“можно ли и в каком режиме запускать именно этот run в этом project/task/workspace/policy context?”**

То есть у MAIster запуск — это не просто создание записи `run`, а **policy-aware orchestration decision**.

Практический смысл этого отличия:

- легче вводить unattended/guarded режимы;
- легче управлять бюджетами;
- легче навешивать trust/capability ограничения;
- легче обосновывать, почему run был разрешён или запрещён;
- легче строить несколько классов запуска: ручной, event-driven, delegated, agent-driven.

### 3.3. Flow graph у MAIster заметно выразительнее HGD

В [compile.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/flows/graph/compile.ts:1) граф не просто читается из YAML, а **нормализуется в исполнимую модель**.

Там есть:

- compile-time graph normalization;
- `decide`;
- `gates`;
- `rework`;
- `finishHuman`;
- `retrySafe`;
- `structured output mismatch policies`.

Почему это важно:

- HGD flow validator в [FlowValidator.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java:1) хорошо защищает текущую DSL-модель, но сама модель уже.
- MAIster делает граф **выразительным языком управления решением**, а не просто маршрутизацией между шагами.

Особенно важны три вещи:

1. `decide`
   Это означает, что outcome может зависеть не только от success/failure, а от интерпретируемого результата ноды.

2. `structured output mismatch`
   Это позволяет превратить structured-output validation в часть управляемой логики graph execution, а не только в ошибку шага.

3. `retrySafe`
   Это создаёт базу для crash recovery semantics, где не все ноды восстанавливаются одинаково.

Именно здесь виден переход от “workflow engine” к “policy-rich graph runtime”.

### 3.4. Runtime MAIster умеет больше, чем просто исполнять шаги

В [runner.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/flows/runner.ts:1) runtime умеет:

- linear execution;
- graph execution;
- crash resume semantics;
- ACP integration;
- human step handling;
- agent step handling;
- CLI step handling;
- artifact recording;
- domain event emission;
- webhook emission.

Это очень сильная точка.

HGD runtime по устройству сильный, но более линейный и продуктово специализированный.
MAIster runtime уже проектируется как **execution substrate** для нескольких классов run.

Ключевой практический эффект:

- новые типы flow/agent modes проще добавлять без ломки ядра;
- recovery/re-dispatch семантика может быть разной по типу ноды;
- ACP и human gating встроены в один исполняющий контур, а не висят сбоку.

### 3.5. Worktree lifecycle у MAIster действительно platform-grade

Эта часть кода — одна из самых убедительных во всём проекте.

См. [workbench-lifecycle/service.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/workbench-lifecycle/service.ts:1) и [worktree.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/worktree.ts:1).

Там видно:

- archive/drop/export/snapshot/handoff как отдельные lifecycle operations;
- session cleanup;
- operation claims;
- authorization hooks;
- worktree creation/removal primitives;
- branch/push/head/local/remote state ops;
- bounded filesystem/path validation.

Почему это существенно:

- workspace перестаёт быть временной директорией “для текущего запуска”;
- он становится **управляемым рабочим объектом** с жизненным циклом;
- человек, агент и система могут передавать его друг другу без потери состояния и без ручной магии.

Это очень усиливает:

- recovery;
- manual takeover;
- auditability;
- branch promotion;
- collaboration;
- безопасную утилизацию старых run/workspace.

У HGD сейчас есть рабочее пространство на run, но нет такого уровня lifecycle semantics вокруг него.

### 3.6. Authz/governance у MAIster глубже HGD

Это видно в [authz.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/authz.ts:1) и [project-members.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/project-members.ts:1).

Что важно:

- есть **global role**;
- есть **project role**;
- есть **action-level matrix** (`PROJECT_ACTION_MIN`);
- есть `requireSession`, `requireActiveSession`, `requireGlobalRole`, project-role checks;
- есть отдельная membership-модель и операции над ней.

Почему это глубже HGD:

- HGD уже имеет рабочую role-based модель, но она в первую очередь системно-ролевая;
- MAIster добавляет явную **матрицу действий**, привязанную к проектному контексту;
- membership — это отдельный домен, а не только поле роли у пользователя.

Практический результат:

- легче управлять multi-project окружением;
- легче вводить новые безопасные operations;
- легче объяснять доступ не через “общую роль в системе”, а через “какое действие в каком проекте можно делать”.

### 3.7. Audit в MAIster сильный, но распределённый

В MAIster audit/traceability не выглядит как единый “runtime audit trail” слой, как в HGD.
Он распределён по нескольким подсистемам:

- review comments в [review-comments/service.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/review-comments/service.ts:1);
- social activity в [activity.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/social/activity.ts:1);
- domain event outbox в [outbox.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/domain-events/outbox.ts:1).

Это не слабость как таковая. Это другой стиль.

HGD audit более централизован:

- проще расследовать один run;
- проще строить explainability вокруг runtime timeline.

MAIster traceability более платформенная:

- лучше для event-driven orchestration;
- лучше для task/run/project correlation;
- лучше для multi-domain platform telemetry.

---

## 4. Что именно HGD стоит заимствовать у MAIster в первую очередь

Ниже — не общие идеи, а конкретные заимствования, которые дадут HGD наибольшее усиление.

### 4.1. `git worktree` как базовая модель runtime workspace

Источник в MAIster:

- [worktree.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/worktree.ts:1)
- [workbench-lifecycle/service.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/workbench-lifecycle/service.ts:1)

Что заимствовать в HGD:

- заменить “директория на run” на “worktree на run”;
- хранить `worktreePath`, `branch`, `baseCommit` как first-class состояние run/workspace;
- добавить операции `archive`, `drop`, `snapshot`, `export-branch`.

Почему усилит HGD:

- даст дешёвую и чистую изоляцию параллельных run;
- упростит recovery после падения backend;
- снимет часть проблем вокруг revisit/rework;
- станет фундаментом для manual takeover и будущей multi-run/multi-project модели.

Что именно улучшится:

- `retry/rework` смогут работать на стабильной ветке/дереве, а не на “временной папке”;
- diff и publish будут опираться на явный git state;
- утилизация старых запусков станет управляемой операцией, а не файловой уборкой.

### 4.2. Workbench lifecycle как отдельный домен, а не побочный код runtime

Источник в MAIster:

- [workbench-lifecycle/service.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/workbench-lifecycle/service.ts:1)

Что заимствовать:

- выделить отдельный HGD-домен жизненного цикла workspace/run после запуска;
- завести явные операции: `stop`, `archive`, `drop`, `snapshot`, `handoff/export`.

Почему усилит:

- сейчас в HGD run lifecycle в основном сосредоточен на запуске, gate-переходах, retry/publish;
- после добавления lifecycle operations run перестанет быть “одноразовой записью” и станет управляемым рабочим активом;
- это резко повысит удобство оператора и снизит стоимость ручных recovery-сценариев.

### 4.3. Action-level authz matrix поверх текущей ролевой модели

Источник в MAIster:

- [authz.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/authz.ts:1)
- [project-members.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/project-members.ts:1)

Что заимствовать:

- поверх текущих ролей HGD ввести таблицу/матрицу `action -> minimal role`;
- отдельно описать project-scoped actions, например:
  - `launchRun`
  - `answerHitl`
  - `manageSchedules`
  - `editSettings`
  - `publishCatalog`
  - `manageMembers`
- при необходимости добавить `project_members` как отдельную модель членства.

Почему усилит:

- снимет часть жёсткости с крупных системных ролей;
- облегчит multi-project будущее;
- даст более прозрачную governance-модель для enterprise-эксплуатации;
- позволит безопаснее расширять внешние API и UI-операции.

Это особенно полезно для HGD, потому что у него уже есть хорошая база auth и security; здесь не надо “переписывать всё”, надо **добавить уровень точности**.

### 4.4. Capability materialization и policy-aware launch

Источник в MAIster:

- [runs.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/services/runs.ts:1)

Что заимствовать:

- отдельный pre-launch слой разрешений и materialization-политик;
- нормализацию того, **какие capabilities/tools/files/settings** реально материализуются в run;
- policy checks до запуска, а не только runtime guardrails после старта.

Почему усилит:

- превратит HGD из “запускаем агента в подготовленном workspace” в “запускаем агента в строго разрешённой execution envelope”;
- сделает безопасность более объяснимой;
- создаст базу для режимов `trusted`, `read-only`, `limited-write`, `external-ops-gated`.

Это одно из самых важных заимствований, если HGD хочет расти в сторону более автономных агентов без потери управляемости.

### 4.5. Выразительный graph compile layer поверх текущего FlowValidator

Источник в MAIster:

- [compile.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/flows/graph/compile.ts:1)
- [runner.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/flows/runner.ts:1)

Что заимствовать:

- отдельный compile step, который превращает flow DSL не просто в parsed model, а в **normal form for execution**;
- поддержку richer outcomes:
  - `decide`
  - `retrySafe`
  - `on_mismatch`
  - richer gate/rework semantics

Почему усилит:

- сегодня HGD хорошо валидирует flow, но execution semantics тесно пришиты к текущей DSL;
- compile layer даст более стабильный контракт между authoring и runtime;
- это сильно упростит развитие flow engine без каскадной ломки существующих нод и переходов.

Практически это позволит:

- делать ветвление по смысловому результату, а не только по `success/failure`;
- аккуратнее обрабатывать structured output validation;
- подготовить основу для более сложных judge/consensus/rework patterns.

### 4.6. Crash-recovery semantics на уровне типов нод, а не только run status

Источник в MAIster:

- [compile.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/flows/graph/compile.ts:1)
- [runner.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/flows/runner.ts:1)

Что заимствовать:

- помечать ноды/типы попыток признаком вроде `retrySafe`;
- различать recovery strategy для разных классов нод;
- хранить явные resume claims / recovery markers.

Почему усилит:

- HGD уже умеет часть resume/recovery, но логика в основном run-oriented;
- node-aware crash semantics дадут намного более надёжное поведение при перезапуске backend или сбое агента;
- это особенно важно, если HGD будет усиливать ACP/live-session сценарии.

### 4.7. Domain-event outbox как отдельный внутренний интеграционный слой

Источник в MAIster:

- [domain-events/outbox.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/domain-events/outbox.ts:1)

Что заимствовать:

- append-only internal domain events;
- запись в одной транзакции с доменным изменением;
- dispatch consumers отдельно от write-path.

Почему усилит:

- снимет часть жёсткой связанности между runtime, webhooks, scheduling и будущими automation-сценариями;
- даст качественную базу для event-driven extensions HGD;
- упростит построение “реакций системы” без прямых вызовов между сервисами.

Это особенно полезно, если HGD будет развивать:

- run schedules;
- reactive retry/recovery;
- внешние уведомления;
- автоматический запуск вспомогательных процессов после завершения run.

### 4.8. Review comments как first-class review domain

Источник в MAIster:

- [review-comments/service.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/review-comments/service.ts:1)

Что заимствовать:

- line-anchored review comments;
- треды review discussion;
- привязку comments к конкретному review-gate visit;
- carry-forward/visibility правил для повторных ревью.

Почему усилит:

- сейчас HGD хорошо поддерживает gate review и rework, но review-коммуникация всё ещё более coarse-grained;
- first-class review thread домен сильно улучшит human approval UX;
- это поднимет качество повторных циклов доработки и объяснимость замечаний.

Это особенно хорошо сочетается с уже сильным audit-слоем HGD.

### 4.9. Membership model для проектов

Источник в MAIster:

- [project-members.ts](/Users/nick/IdeaProjects/human-guided-development/mAIster/web/lib/project-members.ts:1)

Что заимствовать:

- явную `project_members` модель;
- отдельные проектные роли;
- membership CRUD и optimistic concurrency для изменений ролей.

Почему усилит:

- сейчас HGD role-centric;
- membership model позволит лучше ограничивать доступ в multi-project установках;
- это откроет путь к “проект как граница операционной ответственности”, а не только “общая система с ролями”.

---

## 5. Приоритет заимствований для HGD

Если резать по реальной ценности и по вероятному ROI, я бы рекомендовал такой порядок:

1. **`git worktree` + workspace lifecycle**
   Это даст HGD самый большой прирост надёжности runtime и операционной управляемости.

2. **action-level authz + project membership**
   Это даст наибольший прирост в governance без полной архитектурной ломки.

3. **capability materialization / policy-aware launch**
   Это сильнее всего укрепит безопасную автономность агентов.

4. **graph compile layer + richer routing semantics**
   Это даст основу для следующего поколения flow engine.

5. **domain-event outbox**
   Это создаст правильную платформенную основу для будущей реактивности.

6. **review-comments domain**
   Это сильнее всего улучшит human review loop.

7. **node-aware crash recovery**
   Это логичный следующий шаг после worktree и richer runtime model.

---

## 6. Что сделать, чтобы HGD кардинально превзошёл MAIster

Ключевая мысль здесь такая:

- если HGD попытается **просто повторить MAIster по ширине платформы**, он почти наверняка проиграет темп;
- если HGD выберет **асимметричную ставку**, он может стать системой более высокого класса, чем MAIster, но по другой оси.

Если формулировать это «в духе Карпаты», то правильный вопрос не:

> «Как сделать ещё один control plane с большим числом экранов и доменов?»

а такой:

> «Как превратить каждый запуск агента, каждый review и каждый benchmark в данные, которые улучшают всю систему?»

То есть HGD должен пытаться выиграть не в категории **“platform breadth”**, а в категории:

- **rate of improvement**
- **evaluation moat**
- **software 2.0 flywheel**
- **human-attention compression**
- **compiler-like guarantees for agent work**

Проще:

- MAIster сегодня выглядит как **более широкая платформа управления агентами**;
- HGD может стать **лучшей системой измерения, обучения, маршрутизации и улучшения кодинг-агентов**.

Если это удастся, то HGD не просто догонит MAIster. Он станет системой другого порядка: не “platform that runs agents”, а **system that makes agents reliably better over time**.

### 6.1. Не соревноваться с MAIster в ширине UI и количестве доменов

Это самая важная стратегическая развилка.

Плохая стратегия:

- добавить `tasks`;
- добавить `social board`;
- добавить `memberships`;
- добавить `MCP`;
- добавить `workbench`;
- добавить ещё десяток подсистем и надеяться “догнать”.

Почему это плохая стратегия:

- MAIster уже разложен на `flows`, `runs`, `workbench-lifecycle`, `authz`, `project-members`, `domain-events`, `review-comments`, `scheduler`, `mcp`, `agents`;
- это значит, что он уже живёт в логике platform sprawl;
- догонять его “по списку модулей” — это почти всегда путь второго игрока.

Правильная стратегия для HGD:

- оставить HGD **более компактным и дисциплинированным**;
- вложиться в то, что MAIster пока не показывает как центральную ось:
  - benchmark-native execution;
  - self-improving routing;
  - unified audit + eval + review data flywheel;
  - compiler-like flow/runtime guarantees.

То есть HGD должен стать не “ещё одной платформой для агентов”, а **лучшей машиной улучшения агентного качества**.

### 6.2. Превратить каждый run в обучающий пример

Это, вероятно, самый мощный ход из всех.

У HGD уже есть прекрасная база:

- [AuditTxService.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/AuditTxService.java:1)
- [RunLifecycleService.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java:1)
- `artifact_versions`
- `gate_instances`
- benchmark-домен
- токен usage

Что нужно сделать:

1. Ввести **нормализованный слой траекторий run**.
   Не только `audit_events`, а отдельную аналитическую модель уровня:
   - вход задачи;
   - flow version;
   - rule/skill package set;
   - agent / model / session mode;
   - token cost;
   - diff size;
   - сколько было rework;
   - сколько времени ждали человека;
   - итог: approved / rejected / failed / benchmark win-loss.

2. Для каждого rework/gate-решения собирать **label**:
   - тип ошибки;
   - severity;
   - причина reject;
   - был ли rework успешным;
   - повторился ли тот же дефект.

3. Сделать export pipeline в формат, пригодный для:
   - offline eval;
   - routing policy;
   - будущих learned critics / judges;
   - retrieval по похожим run.

Почему это усилит HGD:

- каждая новая задача будет не только “сделана или не сделана”, а станет новым сигналом для улучшения системы;
- появится **data moat**, который MAIster пока не показывает как основную идею;
- со временем HGD сможет выигрывать не количеством экранов, а **скоростью накопления и капитализации опыта**.

Это очень карпатовская ставка:

- не просто писать правила руками;
- а строить **машину сбора supervision signals** из реального продукта.

### 6.3. Слить benchmark и production runtime в единую eval-фабрику

Сейчас benchmark у HGD уже является сильной особенностью. Но его можно сделать не просто сильной фичей, а **ядром всей системы**.

Точки опоры:

- [BenchmarkController.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkController.java:1)
- audit trail
- publication pipeline

Что сделать:

1. Любой production-run, который:
   - получил rework;
   - упал;
   - ушёл в долгий цикл;
   - дал спорный diff;
   автоматически превращать в **benchmark candidate**.

2. Добавить команду/джоб:
   - “promote run to benchmark case”
   - с автоматической фиксацией:
     - instruction;
     - project snapshot;
     - expected artifact/diff;
     - verdict ground truth.

3. Перед публикацией новых:
   - flow version;
   - rule package;
   - skill package;
   - routing policy;
   запускать **regression benchmark suite**.

4. Ввести champion/challenger режим:
   - текущая прод-конфигурация против новой;
   - публикация только при неухудшении по:
     - approve rate;
     - rework rate;
     - cycle time;
     - token efficiency.

Почему это усилит HGD:

- HGD станет не просто runtime, а **CI/CD для качества агентов**;
- любая доработка начнёт проходить через measured regression barrier;
- это создаст очень сильный moat: система будет не только запускать агентов, но и **систематически отбирать лучшие политики исполнения**.

Если довести это до конца, HGD может стать сильнее MAIster именно потому, что будет не шире, а **умнее в отборе и улучшении агентного поведения**.

### 6.4. Построить learned router вместо статического выбора агента

Сегодня в обеих системах есть policy-слой и выбор конфигурации запуска. Но стратегическое преимущество возникает тогда, когда запуск выбирается **не по статической настройке, а по накопленным данным**.

Точки опоры в HGD:

- benchmark;
- audit;
- token usage;
- outcome labels;
- flow / project context.

Что сделать:

1. Завести отдельный routing service, который на вход принимает:
   - тип задачи;
   - проект;
   - ветку;
   - размер diff/контекста;
   - требуемый class of change;
   - исторический профиль похожих задач.

2. На выходе сервис выбирает:
   - какого агента использовать;
   - какой flow;
   - какие rules/skills подключать;
   - какой session mode;
   - какой budget ceiling;
   - нужен ли stricter gate mode.

3. Начать не с “магического ML”, а с простого bandit / score-based router:
   - Thompson sampling;
   - Bayesian win-rate;
   - multi-objective score:
     - approve probability
     - expected rework rate
     - expected token cost
     - expected cycle time

4. Для каждого routing decision сохранять explanation:
   - “chosen because in similar tasks on project X agent Qwen had 18% lower rework rate than Codex at equal cost band”.

Почему это усилит HGD:

- HGD перестанет быть системой “запусти выбранного заранее агента”;
- он станет системой, которая **учится выбирать лучшего исполнителя под конкретную задачу**;
- это один из самых коротких путей к реальному продуктному превосходству.

Если MAIster — platform-first, то HGD может стать **policy-and-eval-first**.

### 6.5. Сделать Flow не просто DSL, а компилируемой программой с гарантиями

Сейчас HGD уже хорошо валидирует flow через [FlowValidator.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java:1).
Но это можно радикально усилить.

Что сделать:

1. Добавить compile stage:
   - parsed flow -> normalized execution graph;
   - explicit node contracts;
   - explicit recovery semantics;
   - explicit mutation envelope.

2. Ввести typed contracts:
   - node input contract;
   - node output contract;
   - allowed file mutation set;
   - required evidence;
   - max cost / max loops / max latency.

3. Ввести compile-time static checks:
   - write set escapes;
   - impossible transitions;
   - recovery ambiguity;
   - missing review evidence;
   - unbounded loops;
   - contract mismatch between adjacent nodes.

4. На runtime enforce these contracts:
   - нода не может менять файлы вне envelope;
   - flow не может завершиться без required evidence;
   - review gate видит именно violations against contract, а не просто “какой-то diff”.

Почему это усилит HGD:

- flow authoring поднимется с уровня “описываем шаги” до уровня “описываем исполнимую и проверяемую программу”;
- агентная работа станет более детерминированной и объяснимой;
- HGD сможет выигрывать по **correctness density**, а не только по функциональности.

Это как раз то место, где можно стать “compiler for agent work”, а не “config editor for workflows”.

### 6.6. Превратить human review из гейта в supervision engine

Сейчас человек в HGD в основном:

- approve;
- request rework;
- пишет комментарий;
- даёт input.

Это хорошо, но недостаточно.

Что сделать:

1. Сделать каждое human-review решение структурированным:
   - defect category;
   - severity;
   - root cause;
   - “what should have happened instead”;
   - accept with caveat / reject / reject-hard.

2. Каждую пару:
   - agent diff
   - reviewer correction
   превращать в supervised sample.

3. Для повторяющихся замечаний автоматически предлагать:
   - новую rule;
   - новый skill fragment;
   - новый benchmark case;
   - новый static policy.

4. Поверх этого построить critic layer:
   - “похожие замечания уже встречались 14 раз”;
   - “этот diff похож на ранее отклонённые security regressions”;
   - “этот run должен был бы быть отправлен на stricter gate mode”.

Почему это усилит HGD:

- человек перестанет быть узким местом и станет **источником обучения системы**;
- каждый review станет не только затратой внимания, но и инвестициями в будущее качество;
- это резко увеличит improvement rate.

Это очень сильная асимметрия против любой платформы, которая рассматривает HITL только как UI-механику.

### 6.7. Автоматически порождать улучшения каталога из production-сбоев

У HGD уже есть publication pipeline и versioned catalog. Это редкая удача: база для self-improving system уже лежит в коде.

Что сделать:

1. Ввести job:
   - анализирует последние N rejected/failed/reworked runs;
   - ищет повторяющиеся failure motifs.

2. Для каждого motif система создаёт proposal:
   - candidate rule update;
   - candidate skill patch;
   - candidate flow patch;
   - candidate benchmark additions.

3. Proposal проходит pipeline:
   - generate
   - review
   - benchmark
   - publish as challenger
   - promote only on measured win.

Почему это усилит HGD:

- каталог перестанет быть статическим артефактом, который люди руками правят время от времени;
- он станет **живой памятью системы**, обновляющейся из production pain.

Это и есть настоящая agent-platform flywheel:

- production -> labels -> hypothesis -> benchmark -> challenger -> promotion -> better production.

### 6.8. Построить лучшую в классе систему “compression of human attention”

В длинной перспективе выигрывает не та система, которая просто запускает больше агентов, а та, которая **лучше экономит внимание сильных людей**.

Что делать:

1. Для review gate показывать не весь diff плоско, а:
   - risk-ranked files;
   - suspected semantic changes;
   - “why this may be wrong” summaries;
   - delta against previous rejected attempts;
   - predicted acceptance probability.

2. Для run console показывать:
   - bottleneck explanation;
   - why the system paused;
   - what minimal human input would most reduce entropy.

3. Для benchmark lab показывать:
   - where exactly agents diverged;
   - which rules/skills correlate with wins;
   - what is the marginal improvement of each policy.

Почему это усилит:

- senior-reviewer throughput вырастет;
- качество human decisions вырастет;
- HITL перестанет быть просто “очередью задач” и станет **high-leverage intervention layer**.

Это ещё одна очень сильная асимметрия: не больше автономии любой ценой, а **более дорогая человеческая мысль на единицу времени**.

### 6.9. Практическая формула превосходства

Если совсем сжать до одной формулы, то HGD может кардинально превзойти MAIster так:

> **Не быть более широкой платформой. Быть системой, которая быстрее и надёжнее улучшает самих агентов, сами flow, сами правила и сам процесс review.**

В инженерных терминах:

- MAIster выглядит как **agent operations platform**;
- HGD должен стать **agent improvement platform**.

Это разный класс ценности.

Если HGD построит:

1. unified run dataset,
2. benchmark-production flywheel,
3. learned router,
4. compiler-like contracts,
5. review-as-supervision,
6. auto-evolving catalog,

то он сможет обогнать MAIster **не количеством возможностей**, а **качеством и скоростью накопления интеллекта системы**.

## 8. Три радикальные идеи, которых нет ни у кого

Ниже — не "заимствования" и не "догоняние MAIster". Это идеи, которые выводят HGD в отдельную категорию. Каждая из них звучит как маленькая вещь, но внутри — системный сдвиг.

---

### 8.1. Flow-as-Tool: агент внутри платформы вызывает flow как функцию

#### Откуда идея

Сейчас в HGD человек запускает flow. Агент — инструмент внутри flow.

Это фундаментальное ограничение. Кarpathy многократно говорил: разница между Software 1.0 и Software 2.0 не в том, что "программы умнее", а в том, что **программу больше не пишут — её запускают с весами**. Следующий шаг — **не писать flow руками и не запускать их вручную**, а дать агенту инструмент вызвать нужный flow как функцию.

То есть: позволить агенту внутри чата сказать:

> "Запусти flow `code-review` над веткой `feature/auth-rework` с параметрами X. Я подожду результата."

И получить ответ обратно в тот же чат-контекст.

#### Что это технически

Это **ACL для запуска flow** — но не Access Control List, а **Agent-Callable Layer**.

Идея простая: каждый published flow может быть помечен как `callable: true` с описанием:
- что он делает (natural language description для LLM);
- какие параметры принимает (`branch`, `project`, `context`);
- какой артефакт возвращает;
- какой минимальный trust level нужен агенту для вызова.

Дальше в HGD появляется chat-endpoint, где агент (Claude/Qwen/etc.) получает список доступных callable-flows как **MCP tools** или **function definitions**. Агент может:

1. вызвать flow как инструмент;
2. дождаться результата (в том числе через HITL-гейт, который открывает человек);
3. получить артефакт/verdict обратно в чат;
4. принять следующее решение на основе результата.

#### Почему это радикально

Сейчас разделение такое:
- **человек** → запускает flow → агент делает работу → человек проверяет.

После этой идеи:
- **агент** → решает, какой flow запустить → запускает → ждёт human gate если нужен → получает результат → делает следующий шаг.

Человек из "диспетчера запусков" становится **редактором политик** ("каким flow агент может пользоваться? какой trust уровень? нужен ли human gate?") и **оператором исключений** ("у агента вопрос — надо ответить").

Это не просто UI-фича. Это **инверсия управления** над всем production-процессом.

#### Практическая реализация в HGD

HGD уже имеет всё необходимое:
- `published flow` как стабильный артефакт → можно сделать callable;
- `gate` как механизм ожидания human input → становится паузой в tool call;
- `AuditTxService` → трейсинг вызовов агента через flow;
- `SecurityConfig` + API keys → контроль trust level для callable-flow.

Что добавить:
1. `callable` flag + `tool_description` на FlowVersion;
2. `/api/agent-chat/{projectId}` endpoint, который возвращает OpenAI-совместимый `functions` список из callable flows;
3. tool call dispatcher, который принимает function call от агента и запускает `RunLifecycleService`;
4. streaming callback обратно в чат с финальным verdict.

Это и есть **HGD как операционная среда для агентов, которые сами решают, что делать дальше**.

---

### 8.2. Flow Gradient: платформа, которая сама себя улучшает

#### Откуда идея

Кarpathy однажды сказал: "The hottest new programming language is English." Но это неточно. Точнее так: "The hottest new programming language is **labelled data from production**."

В HGD уже есть самое ценное — production signals:
- rejected runs;
- rework loops;
- benchmark verdicts;
- gate decision times;
- token cost vs outcome quality.

Проблема в том, что эти сигналы сейчас **не замыкаются обратно** в flow/skill/subagent/project-rules. Человек должен сам проанализировать, сам обновить нужный артефакт и сам опубликовать. Это узкое место.

**Flow Gradient** — это идея построить в HGD систему, которая делает это автоматически.

#### Как это работает

Шаг 1: **Failure motif detector**

Каждую ночь (или после N рабочих run) фоновый job:
- собирает все rejected/reworked/failed runs за период;
- кластеризует их по признакам (тип ошибки из reviewer comment, файлы затронутые в diff, flow version, model, node где упало);
- выявляет паттерны: "в 73% случаев, когда агент трогал `SecurityConfig.java`, gate reject происходил с пометкой 'missing auth check'".

Шаг 2: **Hypothesis generator**

Для каждого паттерна система генерирует candidate improvement:
- новую rule: "при изменении файлов в пакете `bootstrap/Security*` — добавить шаг `security-checklist` в flow";
- новый skill fragment: "security_awareness: [знай, что изменение SecurityConfig требует проверки auth paths]";
- новый gate prompt: "проверь, все ли auth endpoints покрыты новыми правилами";
- новый benchmark case: "задача типа 'добавить эндпоинт X' на проекте Y должна не ломать security coverage".

Шаг 3: **Challenger pipeline**

Candidate improvement не публикуется сразу. Он идёт в:
- автоматический regression benchmark;
- champion vs challenger эксперимент на N следующих run;
- публикацию только при измеримом улучшении reject rate / rework rate / token cost.

Шаг 4: **Human editorial gate**

Перед промоцией каждый proposal проходит through человека. Но не в виде "прочитай и одобри стену текста", а в виде diff:

```
Предлагаемое изменение rule "code-quality-base":
  + при изменении Security* файлов → добавить checklist шаг
  + основание: 73% reject в таких run (последние 30 дней)
  + ожидаемый эффект: -18% reject rate (из benchmark challenger)
[Approve] [Decline] [Edit before approve]
```

#### Почему это системный сдвиг

Сейчас в любой AI platform (и HGD, и MAIster) цикл улучшения выглядит так:
- → production pain → человек замечает → человек пишет новое правило → человек публикует.

**Flow Gradient** делает его:
- → production pain → система замечает паттерн → система предлагает гипотезу → человек одобряет diff → система проверяет на benchmark → промоция.

Это не "убираем человека из цикла". Это **меняем роль человека с "писателя правил" на "редактора предложений"**. Скорость улучшения системы вырастает в разы при том же числе людей.

Это и есть настоящий **Software 2.0 flywheel** — не как метафора, а как инженерная система.

---

### 8.3. Sub-Agent Mesh: flow, который порождает другие flows

#### Откуда идея

В природе сложные задачи не решаются одним агентом, идущим по одному flow. Они решаются **иерархией специализированных агентов**, каждый из которых знает только свою часть.

Это то, что Anthropic называет **multi-agent patterns**: один "оркестратор" понимает задачу в целом, несколько "исполнителей" делают конкретные части, "верификатор" проверяет результат.

HGD сейчас умеет запускать один flow на одном агенте. Это линейная модель.

**Sub-Agent Mesh** — это расширение runtime, где один flow-шаг может **породить дочерний run** (с другим flow, агентом, scope) и дождаться его завершения перед тем, как двигаться дальше.

#### Как это выглядит в DSL

```yaml
nodes:
  - id: plan
    kind: ai
    agent: claude
    instruction: "Проанализируй задачу и создай список подзадач"
    output: subtasks_json

  - id: parallel_impl
    kind: sub_agent_fan_out       # новый тип ноды
    source_node: plan
    source_field: subtasks_json
    sub_flow: feature-impl-flow   # какой flow запускать для каждой подзадачи
    max_parallel: 3
    merge_strategy: concat_artifacts

  - id: integration_review
    kind: ai
    agent: claude
    instruction: "Проверь, что все части работают вместе"
    depends_on: parallel_impl
```

Что здесь происходит:
1. Первый агент анализирует большую задачу и разбивает её на подзадачи.
2. Для каждой подзадачи запускается отдельный **дочерний run** с выбранным flow.
3. Каждый дочерний run имеет свой workspace, свой audit trail, свой gate (если нужен).
4. Когда все дочерние runs завершились — родительский flow продолжается.
5. Следующий агент работает с объединёнными артефактами.

#### Три паттерна Sub-Agent Mesh

**Паттерн 1: Fan-Out / Fan-In (параллельная декомпозиция)**

Большая задача → N независимых подзадач → параллельный запуск → объединение результатов.

Пример: "добавить поддержку нового формата файлов" → параллельно запускаем:
- sub-run 1: парсер;
- sub-run 2: сериализатор;
- sub-run 3: тесты;
- sub-run 4: документация.

**Паттерн 2: Specialist Chain (последовательные специалисты)**

Каждый агент-специалист делает одно и передаёт эстафету следующему.

Пример: "feature dev" → "security review agent" → "performance review agent" → "human final gate".

Каждый специалист работает в отдельном run с отдельным scope и отдельной моделью.

**Паттерн 3: Adversarial Pair (красный и синий агент)**

Один агент делает → другой агент специально ищет ошибки → первый исправляет.

Это красный и синий team в одном automated loop:
- blue_agent: реализует feature;
- red_agent (другой flow, другой system prompt): ищет уязвимости, edge cases, контрпримеры;
- arbiter gate: человек решает, кто прав.

Это радикально усиливает качество без увеличения числа людей.

#### Почему это важно именно для HGD

HGD уже имеет:
- run как единицу выполнения с workspace изоляцией;
- gate как механизм синхронизации;
- artifact_versions как хранилище результатов;
- audit trail для трассировки.

Sub-Agent Mesh не требует переписывать ядро. Нужно:
1. Новый тип ноды `sub_agent_fan_out` / `sub_agent_chain`;
2. Parent-child связь между runs в БД;
3. Merge strategy для artifact объединения;
4. UI: дерево runs вместо плоского списка.

Зато с этим HGD может делать то, что ни один orchestration tool пока не делает естественно: **управляемую иерархию агентных работ с полным audit trail, human oversight на любом уровне дерева и benchmark coverage для каждого паттерна**.

#### Почему это карпатиански правильно

Кarpathy говорил о LLM как об "операционной системе для интеллекта". Sub-Agent Mesh — это **scheduler и process manager** этой операционной системы.

Одиночный агент — это как single-threaded программа 1970-х. Sub-Agent Mesh — это **multi-process execution model** для AI работы.

Разница не в "умнее ли агент". Разница в том, что **сложность задачи перестаёт быть ограничением**: если задача слишком большая для одного контекстного окна — разбей. Если требует разных специализаций — параллелизируй. Если нужна проверка — введи adversarial pair.

Это превращает HGD из "launcher для одного агента" в **operating system for compound AI work**.

---

### 8.4. Как эти три идеи связаны в одну систему

Эти три идеи не просто список feature-wishlist. Они образуют **единую архитектурную ставку**:

```
Flow-as-Tool
    ↓
Агент может выбирать и запускать flows как инструменты
    ↓
Sub-Agent Mesh
    ↓
Flows могут порождать дочерние runs для параллельной / специализированной работы
    ↓
Flow Gradient
    ↓
Платформа учится на результатах и улучшает flows/skills/subagents/project-rules автоматически
```

Вместе это создаёт систему, которая:

1. **Сама решает**, как разбить задачу (Sub-Agent Mesh);
2. **Сама выбирает инструменты** для каждой части (Flow-as-Tool);
3. **Сама учится** на ошибках и улучшает свои инструменты (Flow Gradient).

Человек остаётся в контуре, но уже не как "исполнитель или диспетчер", а как:
- **редактор политик** (какие flows callable, какие trust levels);
- **оратор исключений** (когда агент не уверен);
- **одобряющий улучшения** (Flow Gradient proposals).

Это и есть то, что Кarpathy называет **human-in-the-loop как feature, not as bottleneck**: человек не тормозит систему, а направляет её эволюцию.

Если MAIster — это platform-first:  
> "Мы управляем агентами."

То HGD с этими тремя идеями становится ecosystem-first:  
> "Мы строим систему, которая управляет собой и улучшает агентов — а человек задаёт направление."

---

## 9. Итог

HGD и MAIster — это уже не проекты одного уровня зрелости по ширине платформы.

- **HGD** — более цельный, дисциплинированный и удобный для эксплуатации workflow-centric продукт.
- **MAIster** — более мощная и многослойная агентная платформа.

Главное, что стоит признать по коду:

- HGD уже имеет сильное ядро, которое **не нужно ломать**;
- но именно MAIster показывает, как это ядро можно превратить в **platform-grade control plane**;
- а чтобы **превзойти** MAIster, HGD нужно не только расширяться, но и превратиться в **self-improving eval-native system for code agents**.

То есть правильный путь для HGD — не копировать MAIster целиком, а **достраивать вокруг своего уже сильного runtime/governance ядра те платформенные домены, которые у MAIster уже оформлены как first-class подсистемы**.
