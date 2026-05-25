# Human Guided Development Platform
### Управляемая разработка с кодинг-агентом

---

## Слайд 1 · Проблема: почему кодинг-агента — или SDD-фреймворка — недостаточно

### Рынок инструментов сегодня

| Инструмент | Что решает | Чего не хватает |
|---|---|---|
| **Claude Code / Cursor / Devin** | Автономно пишет код по описанию | Нет контроля качества, нет повторяемости, нет аудита |
| **BMAD / Open Spec / spec.md** | Структурирует промпт, даёт SDD-скелет задачи | Нет оркестрации выполнения, нет точек ревью |
| **GitHub Copilot** | Автодополнение в IDE в реальном времени | Только ассистент, не полноценный агент |
| **Devin / SWE-agent** | Полностью автономный агент на задачу | Чёрный ящик, нет контроля над процессом |

### Три нерешённые проблемы

```mermaid
graph TD
    subgraph P1["❌ Нет управляемого сценария"]
        A1[Разработчик пишет промпт] --> A2[Агент действует\nпроизвольно]
        A2 --> A3[Результат\nнепредсказуем]
    end

    subgraph P2["❌ Нет контроля качества до публикации"]
        B1[Агент пишет код] --> B2[Код идёт в PR]
        B2 --> B3[Ревью —\nпостфактум]
    end

    subgraph P3["❌ Нет аудита и воспроизводимости"]
        C1[Агент что-то сделал] --> C2[Непонятно что\nи почему]
        C2 --> C3[Повторить\nневозможно]
    end
```

### Где находятся существующие инструменты

```
                    УПРАВЛЯЕМОСТЬ
                    высокая
                        │
             HGD ●      │
                        │
   spec.md+агент ●      │      ● Ручная разработка
                        │
        BMAD+агент ●   │
                        │
Devin ●                 │  ● Copilot
────────────────────────┼────────────────────────
                        │                 АВТОНОМИЯ
        низкая          │        высокая
                        │
    Claude Code ●       │
                        │
```

> **Вывод:** SDD-фреймворки решают задачу *что сказать агенту*. Платформа HGD решает задачу *как управлять агентом на протяжении всего цикла разработки* — и делать это повторяемо.

---

## Слайд 2 · Концепция: управляемый агент + граф переходов + человеческие ворота

### Три идеи в основе платформы

**1. Flow как детерминированный граф нод** — задача описывается не одним промптом, а сценарием: последовательностью шагов с условными переходами. Flow хранится в YAML и снэпшотится в момент запуска.

**2. Жёсткое следование сценарию** — агент не принимает решений о следующем шаге. Runtime строго идёт по графу: нода выполнилась → переход по условию (`on_success` / `on_failure` / `on_approve` / `on_rework`).

**3. Два типа человеческих ворот** — платформа останавливается и ждёт человека ровно в двух ситуациях:

| Тип ворот | Когда открывается | Что делает человек | Пример |
|---|---|---|---|
| **Human Approval** | После AI-ноды | Смотрит git-diff, одобряет или отправляет на доработку с инструкцией | Tech Lead ревьюит код |
| **Human Input** | До AI-ноды | Заполняет артефакт (ТЗ, параметры, шаблон) | PO пишет детальное ТЗ |

### Граф типичного Flow

```mermaid
flowchart TD
    START([🚀 Запуск\nfeature request]) --> INIT[command\nИнициализация workspace\ngit clone + setup]
    INIT --> INPUT{human_input\nПродакт заполняет\nдетальное ТЗ}
    INPUT --> AI1[ai\nАгент реализует фичу\n+ skills + rules из каталога]
    AI1 --> APPROVAL{human_approval\nТех-апрувер смотрит diff\nодобряет или на доработку}
    APPROVAL -->|✅ Approve| TERMINAL([terminal\nПубликация в git\nPush + PR])
    APPROVAL -->|🔄 Rework + инструкция| AI1
    APPROVAL -->|❌ Give Up| FAILED([terminal\nFAILED])

    style START fill:#4CAF50,color:#fff
    style TERMINAL fill:#2196F3,color:#fff
    style FAILED fill:#f44336,color:#fff
    style INPUT fill:#FF9800,color:#fff
    style APPROVAL fill:#FF9800,color:#fff
    style AI1 fill:#9C27B0,color:#fff
    style INIT fill:#607D8B,color:#fff
```

### Жизненный цикл Run (машина состояний)

```mermaid
stateDiagram-v2
    [*] --> CREATED : POST /api/runs
    CREATED --> RUNNING : Async start
    RUNNING --> WAITING_GATE : Human gate открыт
    WAITING_GATE --> RUNNING : Approve / Submit / Rework
    RUNNING --> WAITING_PUBLISH : Terminal node достигнута
    WAITING_PUBLISH --> COMPLETED : git push + PR создан
    RUNNING --> FAILED : Ошибка агента / Give Up
    RUNNING --> CANCELLED : Отмена пользователем
    WAITING_PUBLISH --> PUBLISH_FAILED : Ошибка push
    PUBLISH_FAILED --> WAITING_PUBLISH : Retry publish
```

---

## Слайд 3 · Под капотом — часть 1: создание воркспейса и запуск агента

### Что происходит от нажатия «Запустить» до первого результата агента

```mermaid
sequenceDiagram
    actor PO as Product Owner
    participant UI as Web UI
    participant BE as Platform Backend
    participant DB as PostgreSQL
    participant WS as Workspace (Filesystem)
    participant AG as Кодинг-агент (Claude CLI)

    PO->>UI: Запустить run\n{feature_request, flow, project}
    UI->>BE: POST /api/runs
    BE->>DB: INSERT run\n(status=CREATED,\nflow_snapshot_json)
    BE-->>UI: RunId — мгновенно

    Note over BE,AG: Асинхронный поток выполнения
    BE->>DB: UPDATE run status=RUNNING
    BE->>WS: git clone project_repo\n→ /workspace/{run_id}/
    BE->>WS: Записать CLAUDE.md\n(rules из каталога организации)
    BE->>WS: Записать skills/*.md\n(инструкции по технике)
    BE->>WS: Записать prompt.md\n(feature_request + шаблон + контекст)

    BE->>AG: ProcessBuilder:\nclaude --dangerously-skip-permissions -p prompt.md

    Note over AG,WS: Агент работает автономно в workspace
    AG-->>WS: Создаёт / изменяет файлы
    AG-->>WS: Пишет step-summary.json\n(структурированный результат)
    AG-->>BE: Exit code 0

    BE->>DB: INSERT audit_event\n(agent_invocation_finished,\nдлительность, кол-во токенов)
    BE->>DB: UPDATE node_execution\nstatus=SUCCEEDED
    BE->>DB: UPDATE run\ncurrent_node_id → on_success
    Note over BE: Цикл переходит к следующей ноде
```

### Что попадает агенту в воркспейс

```
workspace/{run_id}/
├── CLAUDE.md              ← Rules: глобальные стандарты кода (из каталога)
├── skills/
│   ├── tdd-java.md        ← Skill: как писать тесты на Java
│   ├── ddd-design.md      ← Skill: как проектировать домены
│   └── openapi-first.md   ← Skill: API contract first
├── prompt.md              ← Задача: feature_request + шаблон ноды
├── step-summary.json      ← Данные из предыдущих нод (FTL-шаблоны)
├── .hgsdlc/               ← Метаданные платформы (промпты, логи)
└── [исходный код проекта] ← Реальный git-репозиторий
```

### Какие агенты поддерживаются

```mermaid
graph LR
    BE[Platform Backend\nAiNodeExecutor] --> STRATEGY{CodingAgentPort\nстратегия}
    STRATEGY --> CL[ClaudeCodingAgentStrategy\nclaude CLI]
    STRATEGY --> QW[QwenCodingAgentStrategy\nqwen CLI]
    STRATEGY --> GG[GigacodeCodingAgentStrategy\ngigacode CLI]
    CL --> WS[Workspace]
    QW --> WS
    GG --> WS
```

> **Ключевая идея:** агент получает не просто промпт, а полностью подготовленное рабочее пространство — с правилами, инструкциями по технике, контекстом предыдущих шагов и реальным кодом проекта.

---

## Слайд 4 · Под капотом — часть 2: ворота и завершение

### Human Approval Gate: человек видит diff до публикации

```mermaid
sequenceDiagram
    participant BE as Platform Backend
    participant DB as PostgreSQL
    actor TA as Tech Approver
    participant UI as Web UI
    participant GIT as Git Remote

    BE->>DB: INSERT gate_instances\n(kind=HUMAN_APPROVAL,\nstatus=AWAITING_DECISION)
    BE->>DB: UPDATE run status=WAITING_GATE

    Note over UI,DB: UI polling каждые ~3 секунды
    UI->>BE: GET /api/gates/inbox
    BE-->>UI: [gate: ожидает решения]
    TA->>UI: Открывает гейт

    UI->>BE: GET /api/gates/{id}/changes
    BE-->>UI: git diff — что изменил агент

    alt Tech Approver одобряет
        TA->>UI: ✅ Approve + комментарий
        UI->>BE: POST /gates/{id}/approve
        BE->>DB: UPDATE gate status=APPROVED
        BE->>DB: UPDATE run current_node_id → on_approve
        Note over BE: Run продолжается к следующей ноде
    else Tech Approver отправляет на доработку
        TA->>UI: 🔄 Request Rework\n+ инструкция что исправить\n+ keep_changes / rollback
        UI->>BE: POST /gates/{id}/rework\n{instruction, keep_changes, session_policy}
        BE->>DB: UPDATE gate status=REWORK_REQUESTED
        BE->>DB: INSERT gate_chat_message\n(role=human, content=instruction)
        Note over BE: Агент перезапускается\nс инструкцией по доработке
    end
```

### Завершение: публикация результата в git

```mermaid
flowchart LR
    T[terminal node\nдостигнута] --> C["git add -A\ngit commit"]
    C --> P{publish_mode}
    P -->|branch| PUSH["git push\nwork_branch → remote"]
    P -->|pr| PUSH2["git push\n+ POST /api/pulls\nGitHub / GitLab"]
    P -->|local| LOCAL["только коммит\nбез push"]
    PUSH --> DONE([✅ COMPLETED\nаудит записан])
    PUSH2 --> DONE
    LOCAL --> DONE

    style DONE fill:#4CAF50,color:#fff
```

### Rework Loop: распределение итераций

```mermaid
pie title Сколько итераций делает агент до Approve (целевое)
    "1 итерация — сразу ок" : 55
    "2 итерации — 1 rework" : 30
    "3 итерации — 2 rework" : 10
    "4+ итерации" : 5
```

### Session modes при rework

| Режим | Что происходит | Когда использовать |
|---|---|---|
| `new_session` | Агент стартует с чистой сессией | Независимые задачи, много контекста накоплено |
| `resume_previous_session` | Агент помнит предыдущий диалог | Итеративная доработка, нужен контекст |

---

## Слайд 5 · Каталог: скиллы и правила — накопленные знания организации

### Как организация накапливает знание для агента

```mermaid
graph TD
    subgraph Catalog["📚 Каталог организации"]
        subgraph Rules["Rules — глобальные стандарты (в CLAUDE.md)"]
            R1[java-backend-coding-standards\nHexagonal arch, record-types, JPA]
            R2[git-commit-conventions\nКонвенции коммитов]
            R3[security-checklist\nOWASP top-10 проверки]
        end
        subgraph Skills["Skills — техники выполнения (в skills/*.md)"]
            S1[tdd-java\nКак писать тесты, AAA, MockMvc]
            S2[ddd-design\nДоменное проектирование]
            S3[openapi-first\nAPI contract first подход]
        end
    end

    subgraph Flow["Flow сценарий"]
        FN[ai-нода\nrealize-feature\nrule_refs + skill_refs]
    end

    Rules -->|"включаются глобально"| FN
    Skills -->|"включаются по выбору"| FN

    FN --> AG[Кодинг-агент\nполучает полный контекст]

    style Catalog fill:#E3F2FD
    style Rules fill:#E8F5E9
    style Skills fill:#FFF3E0
```

### Жизненный цикл скилла / правила

```mermaid
stateDiagram-v2
    [*] --> DRAFT : Создание (Flow Configurator)
    DRAFT --> IN_REVIEW : Запрос публикации
    IN_REVIEW --> IN_REVIEW : Аппруверы голосуют\n(нужно N голосов)
    IN_REVIEW --> PUBLISHED : Набраны голоса\n→ автоматический PR в catalog-repo
    IN_REVIEW --> REJECTED : Отклонён командой
    PUBLISHED --> DEPRECATED : Устарел / заменён
```

### Зачем это важно

| Без каталога | С каталогом |
|---|---|
| Каждый flow пишет свои правила заново | Правила написаны один раз, переиспользуются везде |
| Знание разработчика не передаётся агенту | Лучшие практики команды зашиты в Skills |
| Улучшение промпта влияет только на один flow | Улучшение Skill улучшает все flow сразу |
| Нет версионирования инструкций | Полный changelog: кто, когда, что изменил |

> **Ценность:** Skill — это не просто промпт-инструкция. Это накопленное знание команды, которое переиспользуется, версионируется и публикуется в общий каталог.

---

## Слайд 6 · Роли: как поменяется команда

### Кто нужен и что делает

```mermaid
graph TD
    subgraph Setup["🔧 Настройка (разово / переодически)"]
        FC["Flow Configurator\n───────────────\n• Создаёт YAML-описания Flow\n• Управляет Rules и Skills\n• Публикует в каталог\n• Настраивает переходы и промпты"]
        ADM["Admin\n───────────────\n• Настраивает агента (Claude/Qwen)\n• Управляет git-credentials\n• Создаёт пользователей и роли\n• Системные настройки платформы"]
    end

    subgraph PerRun["🚀 Каждый запуск задачи"]
        PO["Product Owner\n───────────────\n• Формулирует feature request\n• Заполняет human_input гейты\n• Предоставляет ТЗ, параметры, контент"]
        TA["Tech Approver\n───────────────\n• Ревьюит git-diff в UI платформы\n• Одобряет или отправляет на доработку\n• Даёт инструкцию по исправлению\n• Задаёт вопросы агенту (Gate Chat)"]
    end

    FC -->|"настраивает"| FLOW[(Flow\nсценарий)]
    ADM -->|"настраивает"| SYS[(Системные\nнастройки)]
    PO -->|"запускает"| RUN[Run]
    FLOW -->|"определяет"| RUN
    RUN -->|"открывает гейты"| TA
    RUN -->|"открывает гейты"| PO

    style Setup fill:#E8F5E9
    style PerRun fill:#E3F2FD
```

### Что меняется по сравнению с традиционной разработкой

| Роль | Раньше | В платформе HGD |
|---|---|---|
| **Senior Developer** | Пишет весь код вручную | Настраивает Flow и Skills, ревьюит результат агента |
| **Junior Developer** | Пишет простые задачи | Запускает подготовленные Flow, заполняет артефакты |
| **Product Owner** | Пишет задачу в Jira | Заполняет структурированные артефакты (human_input) |
| **Tech Lead** | Code review в PR постфактум | Ревью через Human Approval Gate — diff прямо в UI |
| **DevOps** | Поддерживает CI/CD пайплайны | Управляет настройками платформы, credential'ами |

### Минимальный старт и масштабирование

```
Пилот (1 flow):      [Flow Configurator] + [Tech Approver] = 2 человека
Рабочий режим:       + Product Owner                        = 3 человека
Масштабирование:     + Admin + несколько TA и PO            = 5-8 человек
```

> **Минимальный старт:** 1 Flow Configurator + 1 Tech Approver — уже достаточно для первого production run.

---

## Слайд 7 · Измерение автономизации

### Что такое автономизация в платформе

**Autonomy Score** — доля времени, которую агент работал без участия человека.

```
Autonomy Score = 1 − (Σ gate_wait_time) / total_run_time × 100%
```

Дополнительная метрика — плотность ворот:
```
Gate Density = количество_ворот / общее_количество_нод
```

### Метрики которые собирает платформа автоматически

| Метрика | Что показывает | Как улучшать |
|---|---|---|
| **Gate time ratio** | % времени run ожидает человека | Упростить flow, добавить auto-approve для рутинных ворот |
| **Rework rate** | Как часто агент идёт на переделку | Улучшить Skills/Rules, уточнить промпт ноды |
| **Gate count per run** | Количество точек вмешательства человека | Агрегировать шаги, убирать ненужные ворота |
| **Time to approve** | Как быстро реагирует апрувер | Организационный процесс, SLA на ревью |
| **Sessions per node** | Сколько попыток нужно AI-ноде | Качество Skills и промптов |

### Эволюция автономизации одного Flow

```mermaid
xychart-beta
    title "Autonomy Score по месяцам (Flow: реализация фичи)"
    x-axis ["Янв\n(запуск)", "Фев", "Мар", "Апр", "Май", "Июн\n(зрелость)"]
    y-axis "Autonomy Score (%)" 0 --> 100
    line [35, 42, 55, 61, 72, 78]
```

### Где теряется время: пример breakdown одного Run

```mermaid
pie title Распределение времени Run (пример: feature реализация ~4 часа)
    "Агент работает автономно" : 45
    "Ожидание Human Approval (ревью diff)" : 30
    "Ожидание Human Input (заполнение ТЗ)" : 15
    "Команды init + publish" : 10
```

### Как улучшать Autonomy Score

```mermaid
flowchart LR
    M[Высокий\nRework Rate] --> A[Улучшить Skills\nи Rules в каталоге]
    A --> B[Следующие runs\nс меньшим rework]
    B --> C[Autonomy Score\nрастёт]

    D[Долгое\nожидание на гейте] --> E[Пересмотреть\nкритерии ворот]
    E --> F[Параллельный\nревью процесс]
    F --> C
```

> **Цель:** двигать "Агент работает" к 70–80%, не уходя в 100% — контроль качества через Human Approval остаётся ценным.

---

## Слайд 8 · Benchmark: A/B сравнение подходов

### Зачем нужен Benchmark

Прежде чем менять Skills или Rules — можно **измерить**, стало лучше или хуже. Два идентичных Run запускаются параллельно с разными параметрами:

- Агент с новым Skill vs без Skill
- Claude vs Qwen на одной задаче
- Новый промпт vs старый промпт

### Как работает Benchmark

```mermaid
flowchart TD
    B[Создать Benchmark\n{feature_request, flow}] --> AA[ARM A\nRun с текущими Skills]
    B --> AB[ARM B\nRun с новыми Skills]

    AA --> GA{Human Approval\nGate — ARM A}
    AB --> GB{Human Approval\nGate — ARM B}

    GA --> COMP["Сравнение результатов\ngit diff A\ngit diff B\ndiff-of-diffs"]
    GB --> COMP

    COMP --> V[Tech Approver\nвыносит вердикт]
    V -->|"A лучше"| RA[Откатить изменения\nв Skills]
    V -->|"B лучше"| RB[Принять новые Skills\nв каталог]
    V -->|"Ничья"| RD[Решение по другим\nкритериям]

    style B fill:#9C27B0,color:#fff
    style COMP fill:#2196F3,color:#fff
    style V fill:#FF9800,color:#fff
```

### Что сравнивается в Benchmark

| Артефакт | Описание |
|---|---|
| **Git diff ARM A** | Что изменил агент в варианте A |
| **Git diff ARM B** | Что изменил агент в варианте B |
| **Diff-of-diffs** | В чём принципиальная разница между подходами |
| **Время выполнения** | Насколько быстрее/медленнее ARM B |
| **Количество rework** | Насколько чаще агент переделывал в каждом варианте |

> **Результат:** решение об изменении Skills или агента принимается на основе данных, а не интуиции.

---

## Слайд 9 · Развитие: от инструмента к платформе организации

### Что нужно добавить для следующего уровня

#### 1. Общий контекст организации (Organization Context)

Сейчас каждый Flow получает правила и скиллы, но не знает о **контексте организации**: архитектурных решениях, принятых соглашениях, истории инцидентов, техническом долге.

```mermaid
graph LR
    subgraph Now["Сейчас"]
        direction TB
        F1[Flow] --> R1[Rules]
        F1 --> S1[Skills]
        R1 & S1 --> AG1[Агент]
    end

    subgraph Future["Целевое состояние"]
        direction TB
        F2[Flow] --> R2[Rules]
        F2 --> S2[Skills]
        F2 --> CTX["Organization Context\n─────────────────\n• Архитектурные решения (ADR)\n• История запусков агента\n• Кодовые соглашения команды\n• Документация по доменам\n• Актуальный tech debt"]
        R2 & S2 & CTX --> AG2[Агент\nс полным контекстом]
    end

    style CTX fill:#E3F2FD
    style Future fill:#F3E5F5
```

#### 2. Самообучение на основе истории запусков

Платформа накапливает данные: какие Skills повышают Autonomy Score, на каких задачах агент чаще делает rework, какие Rules нарушаются чаще всего.

```mermaid
flowchart LR
    RUN["Завершённые Run-ы\n+ аудит-логи\n+ gate decisions"] --> ANALYZE["Анализ:\n• rework rate по Skills\n• autonomy по типу задачи\n• частота нарушений Rules"]
    ANALYZE --> SUGGEST["Рекомендации:\n• улучшить Skill X\n• добавить Rule Y\n• переписать промпт ноды Z"]
    SUGGEST --> CATALOG["Обновление каталога\n(через review pipeline)"]
    CATALOG --> BETTER["Следующие Run-ы\nработают лучше"]
    BETTER --> RUN
```

### Роадмап развития платформы

| Фаза | Что добавляем | Ожидаемый эффект |
|---|---|---|
| **MVP (сейчас)** | Flow graph + Human Gates + Audit | Контроль и предсказуемость агента |
| **v2: Контекст** | Organization Context Store | Агент знает историю и архитектуру проекта |
| **v3: Аналитика** | Autonomy Dashboard + тренды по Flow | Видно где и почему теряем время |
| **v4: Self-improve** | Auto-suggest улучшений Skills на основе данных | Платформа улучшает сама себя |
| **v5: Multi-agent** | Параллельные агенты в одном Flow | Кратное ускорение сложных задач |

```mermaid
xychart-beta
    title "Целевая эволюция Autonomy Score по фазам"
    x-axis ["MVP\n(сейчас)", "v2\nКонтекст", "v3\nАналитика", "v4\nSelf-improve", "v5\nMulti-agent"]
    y-axis "Autonomy Score (%)" 0 --> 90
    line [40, 55, 65, 75, 85]
    bar [40, 55, 65, 75, 85]
```

---

## Слайд 10 · Итоги: что даёт платформа

### Было → Стало

```mermaid
graph TB
    subgraph Before["❌ Без платформы"]
        B1[Разработчик пишет\nпромпт вручную] --> B2[Агент делает\nчто-то непонятное]
        B2 --> B3[Разработчик правит\nрезультат вручную]
        B3 --> B4[PR без контекста\nи аудита]
    end

    subgraph After["✅ С платформой HGD"]
        A1[PO формулирует\nfeature request] --> A2[Flow оркестрирует\nвыполнение по графу]
        A2 --> A3[Агент работает\nпо Rules + Skills]
        A3 --> A4[Tech Approver\nвидит diff в UI]
        A4 -->|Approve| A5[Публикация\nс полным аудитом]
        A4 -->|Rework| A3
    end

    style Before fill:#FFEBEE
    style After fill:#E8F5E9
```

### Три гарантии платформы

| Гарантия | Механизм | Результат |
|---|---|---|
| **Предсказуемость** | Flow — детерминированный граф с зафиксированным snapshot | Одна задача всегда выполняется по одному протоколу |
| **Контроль качества** | Human Approval gate: diff виден до публикации | Никакой код не уходит без осознанного ревью |
| **Аудит** | Каждое действие (агента, пользователя, системы) записывается в audit_log | Полная воспроизводимость: кто, что, когда и почему |

### Путь к управляемой автономной разработке

```
         Автономия агента
              100% ──────────────────────────────────────── ❌ Черный ящик
                   │                                       (Devin без контроля)
               80% │                              ● Цель платформы HGD v5
                   │                         (высокая автономия + полный контроль)
               60% │               ● HGD сегодня
                   │
               40% │    ● Ручная разработка с агентом
                   │    (промпт → результат → правка)
               20% │
                   │
                0% └────────────────────────────────────────
                   0%        50%                     100%
                         Управляемость процесса
```

> **Ключевой тезис:** не цель — убрать человека из процесса разработки. Цель — сделать его участие **редким, ценным и предсказуемым**, а работу агента — **прозрачной и управляемой**.
