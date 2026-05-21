# Component Diagram — HGD SDLC Platform

```mermaid
graph TD
    subgraph Frontend["Frontend (React + Vite)"]
        UI_RUNTIME["Runtime UI\n(runs, gates, audit)"]
        UI_CATALOG["Catalog UI\n(flows, skills, rules)"]
        UI_BENCH["Benchmark UI"]
        UI_PUBLISH["Publication UI"]
        UI_AUTH["Auth UI"]
    end

    subgraph REST["REST Adapters (adapters/rest/)"]
        CTL_RUN["RuntimeController\n/api/runs/*"]
        CTL_PROJ["ProjectController\n/api/projects/*"]
        CTL_FLOW["FlowController\n/api/flows/*"]
        CTL_SKILL["SkillController\n/api/skills/*"]
        CTL_RULE["RuleController\n/api/rules/*"]
        CTL_BENCH["BenchmarkController\n/api/benchmarks/*"]
        CTL_PUB["PublicationController\n/api/publications/*"]
        CTL_AUTH["AuthController\n/api/auth/*"]
        CTL_SETTINGS["SettingsController\n/api/settings/*"]
    end

    subgraph AppExecution["Application — Execution (application/execution/)"]
        SVC_LIFECYCLE["RunLifecycleService\n(entry point)"]
        SVC_STEP["RunStepService\n(step loop)"]
        SVC_AI["AiNodeExecutionService"]
        SVC_CMD["CommandNodeExecutionService"]
        SVC_GATE["RunGateOrchestrationService"]
        SVC_TX["RunStateTxService\nNodeExecutionTxService\nGateTxService\nAuditTxService"]
        SVC_PUBLISH["RunPublishService"]
        SVC_RESOLVER["GiveUpTransitionResolver"]
    end

    subgraph AppCatalog["Application — Catalog (application/catalog/)"]
        SVC_FLOW_APP["FlowService\n+ FlowValidator"]
        SVC_SKILL_APP["SkillService"]
        SVC_RULE_APP["RuleService"]
    end

    subgraph AppOther["Application — Other Domains"]
        SVC_PROJ_APP["ProjectService"]
        SVC_AUTH_APP["AuthService"]
        SVC_BENCH_APP["BenchmarkService"]
        SVC_PUB_APP["PublicationService"]
        SVC_SETTINGS_APP["SettingsService"]
    end

    subgraph Domain["Domain (domain/)"]
        DOM_EXEC["Execution Entities\nRunEntity, NodeExecutionEntity\nGateInstanceEntity, ArtifactVersionEntity\nAuditEventEntity"]
        DOM_CATALOG["Catalog Entities\nFlowVersion, SkillVersion, RuleVersion"]
        DOM_PROJ["Project"]
        DOM_AUTH["User, AuthSession"]
        DOM_BENCH["BenchmarkRunEntity"]
        DOM_PUB["PublicationRequest, PublicationJob"]
    end

    subgraph Persistence["Persistence Adapters (adapters/persistence/)"]
        REPO_EXEC["Execution Repositories\n(Run, Node, Gate, Artifact, Audit)"]
        REPO_CATALOG["Catalog Repositories\n(Workflow, Skill, Rule)"]
        REPO_OTHER["Other Repositories\n(Project, User, Benchmark, Publication)"]
    end

    subgraph Plugins["Plugin Adapters (adapters/plugin/)"]
        AGENT_CLAUDE["ClaudeCodingAgentStrategy"]
        AGENT_QWEN["QwenCodingAgentStrategy"]
        AGENT_GIGA["GigacodeCodingAgentStrategy"]
        PROC_EXEC["DefaultProcessExecutionAdapter"]
        WORKSPACE["DefaultWorkspaceAdapter"]
    end

    subgraph Infra["Infrastructure"]
        DB[(PostgreSQL / H2)]
        CLAUDE_SDK["Claude Agent SDK\n(external process)"]
        GIT["Git / SCM\n(external)"]
    end

    %% Frontend → REST
    UI_RUNTIME --> CTL_RUN
    UI_CATALOG --> CTL_FLOW
    UI_CATALOG --> CTL_SKILL
    UI_CATALOG --> CTL_RULE
    UI_BENCH --> CTL_BENCH
    UI_PUBLISH --> CTL_PUB
    UI_AUTH --> CTL_AUTH

    %% REST → Application
    CTL_RUN --> SVC_LIFECYCLE
    CTL_PROJ --> SVC_PROJ_APP
    CTL_FLOW --> SVC_FLOW_APP
    CTL_SKILL --> SVC_SKILL_APP
    CTL_RULE --> SVC_RULE_APP
    CTL_BENCH --> SVC_BENCH_APP
    CTL_PUB --> SVC_PUB_APP
    CTL_AUTH --> SVC_AUTH_APP
    CTL_SETTINGS --> SVC_SETTINGS_APP

    %% Execution orchestration
    SVC_LIFECYCLE --> SVC_STEP
    SVC_STEP --> SVC_AI
    SVC_STEP --> SVC_CMD
    SVC_STEP --> SVC_GATE
    SVC_STEP --> SVC_TX
    SVC_GATE --> SVC_PUBLISH
    SVC_LIFECYCLE --> SVC_RESOLVER

    %% Application → Domain
    SVC_STEP --> DOM_EXEC
    SVC_TX --> DOM_EXEC
    SVC_FLOW_APP --> DOM_CATALOG
    SVC_PROJ_APP --> DOM_PROJ
    SVC_AUTH_APP --> DOM_AUTH
    SVC_BENCH_APP --> DOM_BENCH
    SVC_PUB_APP --> DOM_PUB

    %% Application → Persistence (via ports)
    SVC_TX --> REPO_EXEC
    SVC_FLOW_APP --> REPO_CATALOG
    SVC_PROJ_APP --> REPO_OTHER
    SVC_AUTH_APP --> REPO_OTHER
    SVC_BENCH_APP --> REPO_OTHER
    SVC_PUB_APP --> REPO_OTHER

    %% Application → Plugins (via ports)
    SVC_AI --> AGENT_CLAUDE
    SVC_AI --> AGENT_QWEN
    SVC_AI --> AGENT_GIGA
    SVC_CMD --> PROC_EXEC
    SVC_AI --> WORKSPACE

    %% Persistence → DB
    REPO_EXEC --> DB
    REPO_CATALOG --> DB
    REPO_OTHER --> DB

    %% Plugins → External
    AGENT_CLAUDE --> CLAUDE_SDK
    PROC_EXEC --> GIT
    WORKSPACE --> GIT

    %% Constraint notes
    NOTE1["⚠️ adapters/rest must NOT\ndepend on adapters/persistence\n(enforced by ArchUnit)"]
    NOTE2["⚠️ domain must NOT\ndepend on Spring/Jackson"]

    style NOTE1 stroke-dasharray: 3 3
    style NOTE2 stroke-dasharray: 3 3
```
