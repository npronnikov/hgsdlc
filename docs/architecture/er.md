# ER Diagram — HGD SDLC Platform

## Full Data Model

```mermaid
erDiagram
    %% ─── AUTH ────────────────────────────────────
    USERS {
        uuid id PK
        string username
        string display_name
        string password_hash
        string role
        boolean enabled
        timestamp created_at
    }
    SESSIONS {
        uuid id PK
        uuid user_id FK
        string token
        timestamp expires_at
        timestamp created_at
    }

    %% ─── PROJECTS ────────────────────────────────
    PROJECTS {
        uuid id PK
        string name
        string repo_url
        string default_branch
        string status
        uuid last_run_id FK
        timestamp created_at
        timestamp updated_at
        bigint resource_version
    }

    %% ─── CATALOG ─────────────────────────────────
    FLOWS {
        uuid id PK
        string flow_id
        string version
        string canonical_name
        string title
        string status
        string approval_status
        string lifecycle_status
        string publication_status
        string coding_agent
        string start_node_id
        string flow_yaml
        string approved_by
        timestamp approved_at
        timestamp saved_at
        bigint resource_version
    }
    SKILLS {
        uuid id PK
        string skill_id
        string version
        string canonical_name
        string name
        string status
        string approval_status
        string lifecycle_status
        string publication_status
        string coding_agent
        string skill_markdown
        timestamp saved_at
    }
    RULES {
        uuid id PK
        string rule_id
        string version
        string canonical_name
        string title
        string status
        string approval_status
        string lifecycle_status
        string publication_status
        string coding_agent
        string rule_markdown
        timestamp saved_at
    }

    %% ─── EXECUTION ───────────────────────────────
    RUNS {
        uuid id PK
        uuid project_id FK
        string flow_canonical_name
        string flow_snapshot_json
        string run_session_id
        string work_branch
        string target_branch
        string ai_session_mode
        string publish_mode
        string status
        string current_node_id
        string feature_request
        string error_code
        string error_message
        boolean debug_mode
        boolean skip_gates
        string publish_status
        string push_status
        string pr_status
        string published_pr_url
        timestamp created_at
        timestamp started_at
        timestamp finished_at
        bigint resource_version
    }
    NODE_EXECUTIONS {
        uuid id PK
        uuid run_id FK
        string node_id
        string node_kind
        int attempt_no
        string status
        string error_code
        string error_message
        string agent_session_id
        string checkpoint_commit_sha
        boolean checkpoint_enabled
        string step_summary_json
        timestamp started_at
        timestamp finished_at
        bigint resource_version
    }
    GATE_INSTANCES {
        uuid id PK
        uuid run_id FK
        uuid node_execution_id FK
        string node_id
        string gate_kind
        string status
        string assignee_role
        string payload_json
        timestamp opened_at
        timestamp closed_at
        bigint resource_version
    }
    GATE_CHAT_MESSAGES {
        uuid id PK
        uuid gate_id FK
        string role
        string content
        timestamp created_at
    }
    ARTIFACT_VERSIONS {
        uuid id PK
        uuid run_id FK
        string node_id
        string artifact_key
        string path
        string scope
        string kind
        string checksum
        bigint size_bytes
        int version_no
        timestamp created_at
    }
    AUDIT_EVENTS {
        uuid id PK
        uuid run_id FK
        uuid node_execution_id FK
        uuid gate_id FK
        bigint sequence_no
        string event_type
        string payload_json
        string actor_type
        string actor_id
        timestamp event_time
    }

    %% ─── BENCHMARK ───────────────────────────────
    BENCHMARK_CASES {
        uuid id PK
        uuid project_id FK
        string name
        string instruction
        string artifact_type
        string artifact_id
        string artifact_b_type
        string artifact_b_id
        string created_by
        timestamp created_at
    }
    BENCHMARK_RUNS {
        uuid id PK
        uuid case_id FK
        uuid run_a_id FK
        uuid run_b_id FK
        uuid source_run_id FK
        string status
        string human_verdict
        string review_comment
        string diff_a
        string diff_b
        string diff_of_diffs
        string judge_result
        timestamp created_at
        timestamp completed_at
        bigint resource_version
    }

    %% ─── PUBLICATION ─────────────────────────────
    PUBLICATION_REQUESTS {
        uuid id PK
        string entity_type
        string entity_id
        string version
        string canonical_name
        string status
        int approval_count
        int required_approvals
        string last_error
        timestamp created_at
        timestamp updated_at
    }
    PUBLICATION_APPROVALS {
        uuid id PK
        uuid request_id FK
        string approver
        string decision
        string comment
        timestamp created_at
    }
    PUBLICATION_JOBS {
        uuid id PK
        uuid request_id FK
        string entity_type
        string entity_id
        string version
        string status
        string step
        string branch_name
        string pr_url
        int pr_number
        string commit_sha
        int attempt_no
        timestamp started_at
        timestamp finished_at
        timestamp created_at
    }

    %% ─── SETTINGS & IDEMPOTENCY ──────────────────
    SYSTEM_SETTINGS {
        string setting_key PK
        string setting_value
        string updated_by
        timestamp updated_at
    }
    IDEMPOTENCY_KEYS {
        uuid id PK
        string idempotency_key
        string scope
        string request_hash
        string response_json
        timestamp created_at
        timestamp completed_at
    }

    %% ─── RELATIONSHIPS ───────────────────────────
    USERS ||--o{ SESSIONS : "has"
    PROJECTS ||--o{ RUNS : "executes"
    RUNS ||--|{ NODE_EXECUTIONS : "contains"
    RUNS ||--o{ GATE_INSTANCES : "opens"
    RUNS ||--o{ ARTIFACT_VERSIONS : "produces"
    RUNS ||--o{ AUDIT_EVENTS : "logs"
    NODE_EXECUTIONS ||--o{ GATE_INSTANCES : "triggers"
    NODE_EXECUTIONS ||--o{ AUDIT_EVENTS : "logs"
    GATE_INSTANCES ||--o{ GATE_CHAT_MESSAGES : "accumulates"
    GATE_INSTANCES ||--o{ AUDIT_EVENTS : "logs"
    BENCHMARK_CASES }o--|| PROJECTS : "belongs to"
    BENCHMARK_RUNS }o--|| BENCHMARK_CASES : "instantiates"
    BENCHMARK_RUNS ||--o| RUNS : "run_a"
    BENCHMARK_RUNS ||--o| RUNS : "run_b"
    PUBLICATION_REQUESTS ||--|{ PUBLICATION_APPROVALS : "receives"
    PUBLICATION_REQUESTS ||--|{ PUBLICATION_JOBS : "drives"
```

---

## Entity Groups Summary

| Group | Tables | Purpose |
|---|---|---|
| Auth | `users`, `sessions` | Authentication & role-based access |
| Projects | `projects` | SCM repo + run coordination |
| Catalog | `flows`, `skills`, `rules` | Versioned artifact catalog with approval lifecycle |
| Execution | `runs`, `node_executions`, `gate_instances`, `gate_chat_messages`, `artifact_versions`, `audit_events` | Full run graph execution with gates and audit trail |
| Benchmark | `benchmark_cases`, `benchmark_runs` | A/B comparison of coding agent outputs |
| Publication | `publication_requests`, `publication_approvals`, `publication_jobs` | Controlled release pipeline for catalog artifacts |
| Infra | `system_settings`, `idempotency_keys` | Platform config and request deduplication |
