# HG SDLC User Documentation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the developer-oriented root documentation with a navigable Markdown user guide covering current installation paths, coding-agent setup, the external sample catalog, Flow authoring, team configuration, and the system reference.

**Architecture:** Keep the root `README.md` as a compact portal and put task-oriented content under `docs/user-guide/`. Reuse verified facts from runtime code, schemas, existing specifications, deployment files, and the supplied product-documentation HTML while avoiding duplicated normative tables. Each section has its own index and all navigation uses repository-relative Markdown links.

**Tech Stack:** CommonMark/GitHub-Flavored Markdown, Spring Boot/Gradle launch commands, React/Vite/npm launch commands, Docker Compose, ACP coding-agent commands, YAML examples.

---

### Task 1: Build the documentation entry points

**Files:**
- Modify: `README.md`
- Create: `docs/user-guide/README.md`
- Create: `docs/user-guide/getting-started/README.md`
- Create: `docs/user-guide/tutorials/README.md`
- Create: `docs/user-guide/flow-authoring/README.md`
- Create: `docs/user-guide/team-setup/README.md`
- Create: `docs/user-guide/reference/README.md`
- Create: `docs/user-guide/operations/README.md`

- [ ] **Step 1: Replace the root README with a user-facing portal**

Include product purpose, current installation choices, Qwen-only Docker warning, default development login warning, a five-agent support table, first-run link, full section index, and separate links to developer specifications and release notes.

- [ ] **Step 2: Create the main user-guide index**

Organize links by the user journey: install, connect an agent, run the sample, author a Flow, configure a team, use the reference, and operate a deployment.

- [ ] **Step 3: Create focused section indexes**

Each index must explain its section in one paragraph, list every child page in reading order, link back to `docs/user-guide/README.md`, and contain no links to files outside the agreed structure except explicit source/reference links.

- [ ] **Step 4: Verify entry-point navigation**

Run:

```bash
rg -n '\]\([^)]*\.md(?:#[^)]*)?\)' README.md docs/user-guide
```

Expected: every planned user-guide page is reachable from the root README or a section index.

- [ ] **Step 5: Commit the entry points with the completed guide rather than leaving broken links**

Do not create a partial commit until the linked target pages exist.

### Task 2: Document prerequisites and current installation paths

**Files:**
- Create: `docs/user-guide/getting-started/prerequisites.md`
- Create: `docs/user-guide/getting-started/local-installation.md`
- Create: `docs/user-guide/getting-started/docker-installation.md`
- Create: `docs/user-guide/getting-started/coding-agents.md`
- Create: `docs/user-guide/getting-started/first-run.md`
- Create: `docs/user-guide/getting-started/troubleshooting.md`
- Reference: `backend/build.gradle.kts`
- Reference: `frontend/package.json`
- Reference: `deploy/compose.dev.yaml`
- Reference: `deploy/compose.prod.yml`
- Reference: `deploy/.env.prod.example`
- Reference: `deploy/backend.Dockerfile`
- Reference: `deploy/backend-entrypoint.sh`
- Reference: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CodingAgents.java`
- Reference: `backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java`

- [ ] **Step 1: Write the prerequisites page**

State Java 21, Node.js 18+, npm, Git, and Docker Compose requirements; include version-check commands and explain which requirements apply to local versus Docker paths.

- [ ] **Step 2: Write the local installation from a clean clone**

Use repository-relative commands for cloning, PostgreSQL startup, `SPRING_PROFILES_ACTIVE=postgres ./gradlew bootRun`, `npm install`, `npm run dev`, health check, login, shutdown, and the optional H2 path. Explain that `deploy/compose.dev.yaml` runs only PostgreSQL.

- [ ] **Step 3: Write the current production Compose procedure**

Document the need for prebuilt images, `.env.prod`, persistent directories, Qwen `settings.json`, read-only credential mounting, `deploy.sh`, health checks, logs, stop, update, and rollback. Place a visible warning before the commands that the current backend image contains Qwen only.

- [ ] **Step 4: Write the coding-agent matrix and setup workflow**

List exactly `qwen`, `claude`, `gigacode`, `codex`, and `opencode`; copy their default ACP commands and rules filenames from the runtime source. Explain host-side CLI authentication, environment/API-key use, Settings → Runtime, Load Defaults, settings JSON materialization, manual command verification, and model-catalog troubleshooting without inventing provider-specific login commands not verified by this repository.

- [ ] **Step 5: Write the first-run checklist and installation troubleshooting**

Cover health, `admin / admin`, immediate password change outside local development, agent process/model availability, project/catalog readiness, ports, Java mismatch, PostgreSQL failures, missing CLI, bad settings JSON, permission failures, and Docker health errors.

- [ ] **Step 6: Fact-check commands against source files**

Run:

```bash
rg -n 'sourceCompatibility|JavaLanguageVersion|toolchain' backend/build.gradle.kts
rg -n '"dev"|"build"|"typecheck"|"test"' frontend/package.json
rg -n 'qwen --acp|claude-agent-acp|gigacode --acp|codex-acp|opencode acp' backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java
```

Expected: documentation versions, npm scripts, and all five launch commands match repository configuration.

### Task 3: Document the sample catalog and first complete Flow run

**Files:**
- Create: `docs/user-guide/tutorials/test-catalog.md`
- Create: `docs/user-guide/tutorials/run-sample-flow.md`

- [ ] **Step 1: Write the catalog connection tutorial**

Use `https://gitverse.ru/kakvsbere/hgsdlc-catalog` and the branch mapping `qwen`, `claude`, `gigacode`, `codex`, `opencode`. Explain that the selected branch must match the runtime agent and that credentials are required only when repository access requires them.

- [ ] **Step 2: Explain the expected branch contents**

Describe Flow, Skill, and Subagent package layout, semantic equivalence across branches, provider-specific subagent definitions, and the separation of the optional MCP example from the dependency-free smoke Flow.

- [ ] **Step 3: Write the end-to-end sample-run tutorial**

Cover runtime selection, catalog repair/import, publication readiness, test Project creation, repository selection, launch parameters, AI execution, Human Input, command verification, Subagent review, dynamic routing/rework, Human Approval, terminal status, artifacts, audit, logs, diff, and local versus branch/PR publication outcomes.

- [ ] **Step 4: Add explicit recovery paths**

For catalog mismatch, missing model, missing Skill/Subagent, failed command, validation error, and publication error, point to the exact UI area or reference page used for diagnosis.

### Task 4: Build the Flow authoring guide

**Files:**
- Create: `docs/user-guide/flow-authoring/flow-structure.md`
- Create: `docs/user-guide/flow-authoring/nodes.md`
- Create: `docs/user-guide/flow-authoring/routing.md`
- Create: `docs/user-guide/flow-authoring/runtime-variables.md`
- Create: `docs/user-guide/flow-authoring/execution-context.md`
- Create: `docs/user-guide/flow-authoring/artifacts.md`
- Create: `docs/user-guide/flow-authoring/skills.md`
- Create: `docs/user-guide/flow-authoring/subagents.md`
- Create: `docs/user-guide/flow-authoring/mcp.md`
- Create: `docs/user-guide/flow-authoring/retries-and-rework.md`
- Create: `docs/user-guide/flow-authoring/validation-and-debug.md`
- Create: `docs/user-guide/flow-authoring/publishing.md`
- Reference: `docs/agent/create-flow-instruction.md`
- Reference: `backend/src/main/resources/schemas/flow.schema.json`
- Reference: `backend/src/main/resources/schemas/node-ai.schema.json`
- Reference: `backend/src/main/resources/schemas/node-command.schema.json`
- Reference: `backend/src/main/resources/schemas/node-human-input-gate.schema.json`
- Reference: `backend/src/main/resources/schemas/node-human-approval-gate.schema.json`
- Reference: `backend/src/main/resources/schemas/node-terminal.schema.json`
- Reference: `backend/src/main/resources/schemas/skill.schema.json`

- [ ] **Step 1: Write the minimal Flow and package structure**

Give complete `FLOW.yaml` and `metadata.yaml` examples with valid IDs, version, canonical name, coding agent, start/failure nodes, and an AI-to-terminal graph.

- [ ] **Step 2: Document every supported node type**

For `ai`, `command`, `human_input`, `human_approval`, and `terminal`, list purpose, required fields, valid handlers, execution behavior, and a valid YAML fragment.

- [ ] **Step 3: Document routing and loops**

Explain static routing, dynamic `route` selection, custom `on_*` handlers, backward transitions, `max_loop_count`, `keep_changes`, and `session_policy` with a complete writer/critic example.

- [ ] **Step 4: Document variables, context, and artifacts**

Cover `run.*`, `step[nodeId].*`, and `env.*`; FreeMarker guards; `literal` and `artifact_ref`; `by_ref` and `by_value`; scalar artifact-ref limitations; `run` versus `project` scope; `produced_artifacts`; `expected_mutations`; repository aliases; and strict output validation.

- [ ] **Step 5: Document reusable agent components**

Explain Skill and Subagent package layouts, frontmatter/metadata, versioned canonical refs, agent compatibility, node-scoped materialization, provider-specific paths, and when to choose Project Rules, Skill, or Subagent.

- [ ] **Step 6: Document MCP use**

Explain Settings → MCP Servers, `mcp_refs`, snapshots, secret bindings, provider-specific materialization, warnings, and why secrets never belong in Flow YAML.

- [ ] **Step 7: Document retry, rework, gates, and sessions**

Cover `retry_policy`, retryable error codes, manual retry, Human Gate rework, `keep_changes`, new versus resumed ACP sessions, shared-session capability limitations, and takeover.

- [ ] **Step 8: Document validation, debug, and publication**

Include pre-publication checklist, Flow Editor validation, Flow Debug, logs/artifacts/diff/audit, immutable published versions, catalog publication, and result publication as separate concepts.

- [ ] **Step 9: Validate every YAML block against schemas by inspection**

Compare the examples field-by-field with the referenced JSON schemas and `docs/agent/create-flow-instruction.md`; remove any legacy `rule_refs` or string-form handlers.

### Task 5: Build the team and authorization guide

**Files:**
- Create: `docs/user-guide/team-setup/users-and-teams.md`
- Create: `docs/user-guide/team-setup/roles-and-permissions.md`
- Create: `docs/user-guide/team-setup/scopes.md`
- Create: `docs/user-guide/team-setup/project-rules.md`
- Create: `docs/user-guide/team-setup/scm-providers.md`
- Reference: `backend/src/main/java/ru/hgd/sdlc/domain/auth/GlobalRole.java`
- Reference: `backend/src/main/java/ru/hgd/sdlc/domain/auth/TeamRole.java`
- Reference: `frontend/src/shared/rbac/roleModel.ts`
- Reference: `docs/onboarding/developer-onboarding.md`

- [ ] **Step 1: Document user and team administration**

Explain user creation, activation/blocking, team creation/archive, membership, password handling, and the development-only nature of seed credentials.

- [ ] **Step 2: Create the single normative permission matrix**

List global and team roles, mark legacy `TECH_APPROVER`, and map catalog, project, Product Pipeline, Run Console, Gates, schedules, settings, MCP, API keys, and benchmark permissions.

- [ ] **Step 3: Explain scopes with concrete examples**

Describe global operator access, team-owned Projects, inherited Run/Gate visibility, non-disclosure for inaccessible objects, and the backend as the authorization source of truth.

- [ ] **Step 4: Document Project Rules and SCM providers**

Explain bootstrap rules per agent, repository-level instruction links, multi-repository aliases, provider-host compatibility, credentials, publication templates, and branch/PR modes.

- [ ] **Step 5: Cross-check role names and UI guards**

Run:

```bash
sed -n '1,180p' backend/src/main/java/ru/hgd/sdlc/domain/auth/GlobalRole.java
sed -n '1,180p' backend/src/main/java/ru/hgd/sdlc/domain/auth/TeamRole.java
sed -n '1,260p' frontend/src/shared/rbac/roleModel.ts
```

Expected: every documented role exists and the matrix does not grant capabilities beyond backend/frontend policy.

### Task 6: Build the system reference

**Files:**
- Create: `docs/user-guide/reference/capability-map.md`
- Create: `docs/user-guide/reference/flow-yaml.md`
- Create: `docs/user-guide/reference/runtime-settings.md`
- Create: `docs/user-guide/reference/api-and-webhooks.md`
- Create: `docs/user-guide/reference/run-lifecycle.md`
- Create: `docs/user-guide/reference/errors.md`
- Create: `docs/user-guide/reference/glossary.md`
- Reference: `/Users/nick/Downloads/index.html`
- Reference: `docs/spec/README.md`
- Reference: `docs/spec/execution/`
- Reference: `docs/spec/api_keys/spec.md`
- Reference: `docs/spec/webhooks/spec.md`

- [ ] **Step 1: Port the capability map from the supplied product documentation**

Group current functions under access, projects, catalog, Flow design, execution, Human in the Loop, artifacts, publication, integrations, observability, benchmark, and assistant. Link each capability to the user-guide page that explains it and link technical specifications only as secondary references.

- [ ] **Step 2: Create the compact Flow YAML field reference**

Use tables for top-level fields, each node type, common node fields, handlers, context entries, artifacts, retry/rework, and publication-related settings. Point detailed examples to the Flow authoring guide.

- [ ] **Step 3: Document runtime settings**

Cover agent/model/launch command, settings JSON, workspace, language, timeouts, parallel-run policy, ACP capacity/idle timeouts, catalog, SCM, MCP, API keys, webhooks, metrics, and workspace cleanup with permission and secret-handling notes.

- [ ] **Step 4: Document API/webhooks and Run lifecycle**

Explain session versus API-key authentication, project-scoped API keys, webhook direction and delivery diagnostics, schedules, external launches, Run statuses, queueing, nodes, Gates, retry/recover/cancel, and publication statuses.

- [ ] **Step 5: Create the error reference and glossary**

Group errors by installation, catalog, Flow validation, workspace/Git, agent/ACP, artifacts, Gate, and publication. Port the shared product vocabulary and language conventions from the supplied HTML.

### Task 7: Build operations pages and connect existing release material

**Files:**
- Create: `docs/user-guide/operations/backup-and-restore.md`
- Create: `docs/user-guide/operations/upgrading.md`
- Reference: `deploy/backup-postgres.sh`
- Reference: `deploy/rollback.sh`
- Reference: `docs/releases/upgrade-1.0.0-to-2.0.0.md`
- Reference: `docs/releases/upgrade-2.0.0-to-2.1.0.md`
- Reference: `docs/releases/release-notes-2.0.0.md`
- Reference: `docs/releases/release-notes-2.1.0.md`

- [ ] **Step 1: Write backup and restore instructions**

Document the existing backup script, retention, safe restore order, verification, and the need to test restore separately.

- [ ] **Step 2: Write the upgrade index**

Explain immutable image tags, previous/current tags, deploy, health verification, rollback, database backup, and link each existing version-specific migration guide and release note.

### Task 8: Verify the complete documentation set

**Files:**
- Modify if needed: `README.md`
- Modify if needed: `docs/user-guide/**/*.md`

- [ ] **Step 1: Check Markdown formatting**

Run:

```bash
git diff --check
```

Expected: exit code 0 and no whitespace errors.

- [ ] **Step 2: Check for stale absolute paths and placeholders**

Run:

```bash
rg -n '/Users/|human-guided-development|TBD|TODO|FIXME|docs/installation\.md' README.md docs/user-guide
```

Expected: no matches.

- [ ] **Step 3: Check the exact agent and catalog mappings**

Run:

```bash
rg -n 'gitverse\.ru/kakvsbere/hgsdlc-catalog|`qwen`|`claude`|`gigacode`|`codex`|`opencode`' README.md docs/user-guide
```

Expected: the catalog URL is present and every runtime ID appears in the agent and catalog instructions.

- [ ] **Step 4: Resolve all local Markdown links**

Run a read-only link checker that scans `README.md` and `docs/user-guide/**/*.md`, ignores `http`, `https`, and page anchors, resolves each remaining target relative to its source file, and exits non-zero for a missing target.

Expected: `0 broken local links`.

- [ ] **Step 5: Review the user journey manually**

Starting at `README.md`, follow links in order through local installation, coding-agent setup, test catalog, sample run, minimal Flow, roles/scopes, capability map, troubleshooting, and operations. Verify that each page links back to its section index.

- [ ] **Step 6: Commit the complete documentation**

```bash
git add README.md docs/user-guide
git commit -m "docs: add complete user guide"
```

Expected: one atomic documentation commit containing the root portal and all linked user-guide pages.
