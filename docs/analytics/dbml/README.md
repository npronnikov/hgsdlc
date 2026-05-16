# HGSDLC — Модель данных

## Обзор

Платформа управляет управляемым выполнением задач кодинг-агентом через граф нод (Flow). Схема содержит **22 таблицы**, сгруппированных в 6 смысловых доменов.

| Домен | Таблицы |
|---|---|
| Аутентификация | `users`, `user_roles`, `sessions` |
| Каталог правил | `rules` |
| Каталог скиллов | `skills`, `skill_files`, `tags` |
| Каталог флоу | `flows` |
| Проекты | `projects` |
| Runtime | `runs`, `node_executions`, `gate_instances`, `gate_chat_messages`, `artifact_versions`, `audit_events` |
| Публикация | `publication_requests`, `publication_approvals`, `publication_jobs` |
| Бенчмарк | `benchmark_cases`, `benchmark_runs` |
| Инфраструктура | `idempotency_keys`, `system_settings` |

---

## Описание групп таблиц

### Аутентификация (`auth`)

**`users`** — пользователи платформы. Используется token-сессионная аутентификация.

**`user_roles`** — множество ролей пользователя. Введено позднее (`026-auth-user-roles`) для поддержки нескольких ролей. Исторически основная роль хранится также в `users.role`.

**`sessions`** — активные Bearer-сессии. Токен проверяется фильтром `TokenAuthFilter` при каждом запросе.

---

### Каталог: Rules, Skills, Flows

Все три сущности каталога (`rules`, `skills`, `flows`) имеют идентичную структуру жизненного цикла:

- **Версионирование**: каждая запись — отдельная неизменяемая версия. Логический идентификатор (`rule_id`, `skill_id`, `flow_id`) одинаков для всех версий, `canonical_name` = `{id}@{version}` уникален.
- **Статусы**: `status` (DRAFT/PUBLISHED), `approval_status` (DRAFT/PENDING_APPROVAL/PUBLISHED/REJECTED), `lifecycle_status` (ACTIVE/DEPRECATED/ARCHIVED), `publication_status` (DRAFT/PENDING_APPROVAL/PUBLISHED/FAILED).
- **Форк**: `forked_from` хранит `canonical_name` родительской версии.
- **Иммутабельность**: триггер `forbid_published_catalog_mutation` запрещает UPDATE/DELETE опубликованных записей.

**`rules`** — правила для кодинг-агента (инструкции в Markdown). Одно правило = одна версия.

**`skills`** — скиллы — пакеты инструкций. Тело скилла хранится как набор файлов в `skill_files` (с версии пакета v1.1; `skill_markdown` — legacy).

**`skill_files`** — файлы пакета скилла: `instruction` (SKILL.md), `script` (scripts/*.sh), `template`, `asset`. Уникальность: `(skill_version_id, path)`.

**`tags`** — справочник тегов каталога. Теги хранятся как JSON-строки в полях `tags_json` сущностей.

**`flows`** — графы выполнения задач в виде YAML. Описывают ноды: `ai`, `command`, `human_approval`, `human_input`, `terminal`.

---

### Проекты

**`projects`** — репозитории, к которым привязаны запуски. Хранят URL git-репозитория и ветку по умолчанию. `last_run_id` — soft-ссылка на последний запуск (не FK).

---

### Runtime

**`runs`** — главная операционная таблица. Один запуск = один запуск флоу для проекта. Хранит снимок флоу (`flow_snapshot_json`) в момент старта, текущий статус и полную публикационную информацию (PR, commit SHA).

**`node_executions`** — попытки выполнения нод. Нода может выполняться несколько раз (`attempt_no`). Каждая попытка может иметь git-чекпоинт и ID AI-сессии агента.

**`gate_instances`** — открытые gate-ноды, ожидающие решения человека. `HUMAN_APPROVAL` требует approve/reject; `HUMAN_INPUT` — ввода текста. К gate привязаны сообщения чата.

**`gate_chat_messages`** — диалог оператора с AI в контексте gate (уточнение задачи, обсуждение дифа).

**`artifact_versions`** — файловые артефакты, порождаемые нодами (вопрос, спецификация, diff, etc.). Upsert по `(run_id, node_id, artifact_key)` — обновление счётчиком `version_no`.

**`audit_events`** — append-only лог всех событий запуска. Монотонный `sequence_no` гарантирует порядок. Покрывает: старт/финиш нод, действия в gate, вывод агента, ошибки.

---

### Публикация

**`publication_requests`** — заявки на публикацию версии каталожного элемента в git. Unique constraint: одна заявка на версию.

**`publication_approvals`** — решения (APPROVE/REJECT) рецензентов по заявке.

**`publication_jobs`** — фоновые задания git-операций: clone → write → commit → push → create_pr → merge_pr → update_db. Каждый retry — новая запись.

---

### Бенчмарк

**`benchmark_cases`** — тест-кейсы для A/B сравнения кодинг-агентов. Содержат общее задание и опциональные ссылки на два сравниваемых артефакта каталога.

**`benchmark_runs`** — результаты конкретного A/B запуска. Хранят диф варианта A, диф варианта B, diff-of-diffs, решение AI-судьи и финальный вердикт оператора.

---

### Инфраструктура

**`idempotency_keys`** — защита от дублирования API-запросов. Кеширует ответ по паре `(idempotency_key, scope)`.

**`system_settings`** — глобальные настройки платформы (URL агентов, таймауты и т.д.). Key-value хранилище.

---

## ER-диаграмма

```mermaid
erDiagram
    users {
        uuid id PK
        varchar username
        varchar display_name
        varchar role
        varchar password_hash
        boolean enabled
        timestamptz created_at
    }
    user_roles {
        uuid user_id PK,FK
        varchar role PK
    }
    sessions {
        uuid id PK
        uuid user_id FK
        varchar token
        timestamptz expires_at
        timestamptz created_at
    }
    rules {
        uuid id PK
        varchar rule_id
        varchar version
        varchar canonical_name
        varchar status
        varchar title
        varchar coding_agent
        text rule_markdown
        varchar approval_status
        varchar lifecycle_status
        varchar publication_status
        timestamptz saved_at
    }
    skills {
        uuid id PK
        varchar skill_id
        varchar version
        varchar canonical_name
        varchar status
        varchar name
        varchar coding_agent
        text skill_markdown
        varchar approval_status
        varchar lifecycle_status
        varchar publication_status
        timestamptz saved_at
    }
    skill_files {
        uuid id PK
        uuid skill_version_id FK
        varchar path
        varchar role
        boolean is_executable
        text text_content
    }
    tags {
        varchar code PK
        varchar name
    }
    flows {
        uuid id PK
        varchar flow_id
        varchar version
        varchar canonical_name
        varchar status
        varchar title
        varchar coding_agent
        text flow_yaml
        varchar approval_status
        varchar lifecycle_status
        varchar publication_status
        timestamptz saved_at
    }
    projects {
        uuid id PK
        varchar name
        varchar repo_url
        varchar default_branch
        varchar status
        uuid last_run_id
    }
    runs {
        uuid id PK
        uuid project_id FK
        varchar flow_canonical_name
        varchar status
        varchar current_node_id
        text feature_request
        varchar publish_mode
        varchar publish_status
        boolean debug_mode
        boolean skip_gates
        timestamptz created_at
    }
    node_executions {
        uuid id PK
        uuid run_id FK
        varchar node_id
        varchar node_kind
        int attempt_no
        varchar status
        boolean checkpoint_enabled
        varchar agent_session_id
    }
    gate_instances {
        uuid id PK
        uuid run_id FK
        uuid node_execution_id FK
        varchar gate_kind
        varchar status
        varchar assignee_role
        text payload_json
    }
    gate_chat_messages {
        uuid id PK
        uuid gate_id FK
        varchar role
        text content
        timestamptz created_at
    }
    artifact_versions {
        uuid id PK
        uuid run_id FK
        varchar node_id
        varchar artifact_key
        varchar path
        varchar scope
        varchar kind
        int version_no
    }
    audit_events {
        uuid id PK
        uuid run_id FK
        uuid node_execution_id FK
        uuid gate_id FK
        bigint sequence_no
        varchar event_type
        varchar actor_type
        text payload_json
    }
    publication_requests {
        uuid id PK
        varchar entity_type
        varchar entity_id
        varchar version
        varchar status
        int approval_count
    }
    publication_approvals {
        uuid id PK
        uuid request_id FK
        varchar approver
        varchar decision
    }
    publication_jobs {
        uuid id PK
        uuid request_id FK
        varchar entity_type
        varchar status
        varchar step
        varchar branch_name
        varchar pr_url
    }
    benchmark_cases {
        uuid id PK
        uuid project_id FK
        varchar name
        text instruction
        varchar artifact_type
        varchar artifact_id
    }
    benchmark_runs {
        uuid id PK
        uuid case_id FK
        varchar artifact_type
        varchar coding_agent
        uuid run_a_id
        uuid run_b_id
        uuid source_run_id
        varchar status
        varchar human_verdict
    }
    idempotency_keys {
        uuid id PK
        varchar idempotency_key
        varchar scope
        varchar request_hash
        jsonb response_json
    }
    system_settings {
        varchar setting_key PK
        text setting_value
        timestamptz updated_at
    }

    users ||--o{ user_roles : "has"
    users ||--o{ sessions : "has"
    skills ||--o{ skill_files : "contains"
    projects ||--o{ runs : "has"
    projects ||--o{ benchmark_cases : "has"
    runs ||--o{ node_executions : "has"
    runs ||--o{ gate_instances : "has"
    runs ||--o{ artifact_versions : "produces"
    runs ||--o{ audit_events : "logs"
    node_executions ||--o{ gate_instances : "opens"
    node_executions ||--o{ audit_events : "logs"
    gate_instances ||--o{ gate_chat_messages : "has"
    gate_instances ||--o{ audit_events : "logs"
    publication_requests ||--o{ publication_approvals : "receives"
    publication_requests ||--o{ publication_jobs : "spawns"
    benchmark_cases ||--o{ benchmark_runs : "has"
```
