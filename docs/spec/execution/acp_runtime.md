# ACP Runtime

The runtime launches coding agents through Agent Client Protocol (ACP). The existing
`runtime.agent_launch_command.<agent>` setting is still the editable command, but in
ACP mode it starts the ACP server process, for example `qwen --acp` or
`npx -y @agentclientprotocol/codex-acp`. Prompt text and model selection are sent
through ACP, not shell placeholders.

The worker loads `HGSDLC_AGENT_PROFILE_FILE` at startup. The same
`HGSDLC_AGENT_AUTH_MODE` applies to all agents. Separate workers require
`profile`. Standalone defaults to `local` and also accepts a settings-only file.
Standalone with `profile` uses worker authentication. The API needs neither file
nor credentials. A missing section in profile mode blocks the selected process
before spawn. It does not prevent worker registration.

Run, assistant, model discovery and MCP probes use the selected agent's section.
Only public settings go to the workspace. The launcher prepares credentials for
the process separately. A configured node model takes precedence over defaults.
Restart every worker after changing the mounted profile and check the agent to
refresh the shared model catalog. Resume sessions created in the same mode.

### Operator connections and model discovery

A worker uses `HGSDLC_AGENT_AUTH_MODE=profile` and reads
`HGSDLC_AGENT_PROFILE_FILE=/run/secrets/hgsdlc-agents/profile.yaml` from its read-only
Secret. Only configured agents need sections (`qwen`, `gigacode`, `claude`, `codex`). Each `connection` contains an
absolute HTTPS `baseUrl` with its API prefix, `apiKeyFile`, and the gateway ID
`defaultModel`. The optional `caFile` names a trusted PEM certificate. Both
files are siblings of the YAML. The API key is one non-empty line. Public
`settings` remain separate. Remove legacy `auth` blocks and manual provider lists.
Local mode accepts public settings only. See [profile examples](../../user-guide/getting-started/coding-agents.md#пример-profileyaml).

During discovery, the worker preserves the gateway's model order and matches
ACP choices to provider IDs. Qwen and GigaCode use Anthropic Messages with bearer
authentication for the catalog. Claude uses Messages with `x-api-key` and
`anthropic-version`. These agents use `/v1/models` under the API prefix,
appending `/v1` once. Codex requires a streaming Responses endpoint and uses
`/models` under its configured API root with bearer authentication.

`defaultModel` initializes the CLI. An exact gateway ID wins, followed by a unique
case-insensitive match. A successful catalog without the requested ID starts
diagnostics with its first entry. Only HTTP 404 and 405 permit fallback to
`defaultModel`. Discovery failures do not replace the last successful snapshot
with built-in CLI models. The shared catalog stores confirmed ACP IDs, including
provider suffixes. Run selection, substitution confirmations and strict
`RUN_MODEL_UNAVAILABLE` checks follow the existing resolution rules.

The worker keeps the last confirmed gateway catalog separately for each agent.
A cold worker loads it on demand. A check fetches a fresh candidate and publishes
it only after a successful ACP session. Qwen and GigaCode use the gateway ID in
their provider settings and retain the full ACP ID in Run. Claude ACP can report
only the model selected at startup alongside built-in aliases. The worker starts
a new Claude process when the requested Run model changes and verifies the ID
against that session. Codex ACP exposes effort variants of a provider ID. The
generated catalog requests only `[none]` until additional levels are verified.
A Messages-only endpoint cannot handle Codex Responses requests.

Deploy a matching worker image and immutable Secret together. Drain each worker,
restart it with the new profile and compare the discovered catalogs before
resuming assignment. Roll back the image and Secret together if verification fails.

### Worker filesystem isolation

The worker reads `hgsdlc.worker.agent-sandbox` at startup. The default is
`off`. The shipped split worker templates select `landlock` explicitly. This
requires a Linux worker in profile mode using the native supervisor. A delegated
cgroup or standalone role rejects that choice. Verify Linux Landlock ABI 3 or
later, openat2 and the deployed seccomp profile with
`hgsdlc-process-supervisor self-check landlock`. Java and the native helper must
both support protocol v2, even with sandboxing off. The worker refuses startup
when mandatory checks fail. A failed launch cannot retry as off.

The authenticated START carries the launch permissions. The parent pins paths
and prepares the rules. The payload applies them before exec and descendants
inherit them. STARTED records fork. A later sandboxError identifies the failed
stage and errno. The owner waits for evidence that the whole tree stopped.

* Agents, Git children and Shell steps may modify their assigned workspace.
  Run agents and Shell steps get the entire Run, including all repositories,
  Git metadata, issued credentials and `.hgsdlc/acp/process.json`. Treat files
  written there as untrusted input. A nested cwd does not narrow the Run.
* Assistant, discovery and diagnostic launches have a session or probe directory.
  The Final Judge can write its judge directory and read both complete inputs,
  including any credentials they contain. Java ACP reads and writes also check
  the owner and resolve file paths. A symlink does not extend the grant.
* A private launch directory holds HOME, selected settings and temporary files.
  Run history stays on the workspace volume. The selected CLI can read its
  credentials. The shared dependency mount is read-only for project jobs and Run
  agents. Keep credentials, private project files and user settings out of it.
* Landlock here mediates filesystem access. It permits arbitrary executable
  names, with OS permissions still in force. It leaves network access to the
  container network policy. A login shell in local mode can introduce new
  variables, commands and credentials through its startup scripts.

### Git over SSH

A split worker with Landlock can mount a dedicated read-only directory such as
`HGSDLC_WORKER_GIT_SSH_DIR=/home/app/.ssh`. Leave the setting empty or unset to
disable the grant. Supply a passphrase-free `id_ed25519` owned by the worker
(mode 0400 or 0600) and a verified `known_hosts`. Mount regular files outside
the workspace. The worker validates the directory at startup.

Platform Git, ACP agents and Shell steps use `GIT_SSH_COMMAND` with explicit
paths, batch mode and strict host key checking. Each launch keeps its private
HOME. Every Run on the worker can read and copy the key. Restart all affected
workers after rotating the files. Merge Request operations still use the SCM API token.

### Child process environment

The worker replaces the JVM environment before launching Bash, Git, an ACP
bridge or a supervised job. This applies to direct launches, POSIX process
groups, cgroups and the native supervisor, including when Landlock is off.
The macOS memory probe runs `/usr/bin/vm_stat` with only `LC_ALL=C`.
Catalog Git uses a separate minimal environment with absolute search paths,
Windows SystemRoot when applicable, explicit Git settings and `GIT_TERMINAL_PROMPT=0`.

The base includes nonblank `LANG`, `LC_CTYPE`, `LC_ALL` and `TZ`, absolute
`HOME`, `TMPDIR`, `JAVA_HOME`, `SystemRoot`, `TEMP`, `TMP` and `USERPROFILE`,
and absolute entries of `PATH`. The shipped runtime sets `HGSDLC_IMAGE_RUNTIME=true`
to select a fixed image search path. On Windows the worker adds the selected
Git Bash tools. Jobs add their own parameters, including Git prompt controls.
MCP server variables travel in the ACP session request.

In `local`, the worker reads the selected CLI's directories and runs a login
shell. Shell startup files and the configured command can export additional
variables. In `profile`, Bash skips startup files. The launcher filters competing
authentication overrides and prepares a private home from the selected section.
Codex receives `CODEX_API_KEY` and a private Responses provider configuration.
Claude receives `ANTHROPIC_API_KEY`, `ANTHROPIC_BASE_URL` and `ANTHROPIC_MODEL`.
Qwen and GigaCode receive `OPENAI_API_KEY` and private provider settings.
An optional private CA goes to `NODE_EXTRA_CA_CERTS` or `CODEX_CA_CERTIFICATE`.
The key is passed through the selected child environment only.
The history directory belongs to the job.

The supervisor receives the prepared job environment, including explicitly
issued credentials, a launch ID and a control nonce. It removes the nonce before
exec. The self-check receives only the probe directory. Environment filtering
limits inheritance. A process with permission to read another process's initial
environment can still access it via Linux procfs. See [ProcessBuilder](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/ProcessBuilder.html)
and [proc_pid_environ](https://man7.org/linux/man-pages/man5/proc_pid_environ.5.html).

Runtime settings:

- `runtime.agent_launch_command.<agent>`: ACP server startup command for the selected agent.
- `runtime.ai_timeout_seconds`: deadline for the AI attempt, including the prompt,
  child completion, status queries and parent finalization.
- `runtime.acp_max_live_processes`: maximum live ACP processes per worker shared by Runs, Assistant and benchmarks. Model discovery has one additional temporary process slot per worker.

Each worker manages its own ACP processes. A Run uses the pool of its assigned
worker. The API forwards workspace operations to that worker, and the standalone
application hosts the API and worker in one JVM. Worker monitoring reports pool
usage and applied settings revision per worker. [Backend roles and ownership](run_lifecycle/design.md#роли-backend)

A Run tick can reuse an ACP process for adjacent compatible AI nodes. Before a
shell attempt, the worker confirms the exit of the ACP tree and checks its Run
admission again before preparing the checkpoint. Each tick confirms all native
processes it started before releasing its workspace writer registration.
The worker uses exact launch tickets to confirm exit and releases the ACP
registration after that confirmation. Failures to persist diagnostic process
state do not retain confirmed process slots. The `acp-deferred-cleanup` job
retries outstanding cleanup, including Final Judge slot releases.
Each user's Assistant or Gate chat has its own ACP session. The first request
uses `session/new`. Each subsequent request starts a process, restores the
agent's encrypted checkpoint from the database and calls `session/load`.
After confirming process termination, the worker saves the new checkpoint
before removing the temporary workspace. The chat transcript serves the UI.
The next prompt includes the new question and current page data without
replaying that transcript. A Gate discussion never resumes a node's session.
An unconfirmed checkpoint blocks continuation until the user clears the chat.

The Final Judge of a benchmark uses one managed `WorkerRunProcesses.Task` for
its ACP turn, including all internal session retries. The task confirms exit
of each native process group and its descendants before the Judge reads the
result. The Judge holds its workspace writer permit from before reserving
capacity through evaluation and the final attempt to release the reservation.
Both the global ACP slot and the Benchmark slot remain reserved across process
restarts and result validation.

A cleanup failure interrupts the Judge evaluation, even if the agent has
already written a valid result. The current attempt follows the existing
Worker recovery path without publishing a Judge result. Unconfirmed launches
retain their tickets, workspace protection and slot reservation, including
launches for which no process handle was returned. The reservation becomes
available after confirmed cleanup or safe Worker recovery. Deferred cleanup
uses the case's process-recovery permit to exclude concurrent workspace
writers and retention cleanup.

The shared model catalog is valid for 24 hours by default. Reading an expired
or missing catalog triggers one worker probe for the agent, shared by concurrent
readers. The worker publishes the new snapshot after a successful probe.

## MCP servers for AI nodes

For Claude, Codex, Qwen and GigaCode the worker sends the current node's
`resolved_refs` from the Run snapshot as `mcpServers` in both
[ACP session requests](https://agentclientprotocol.com/protocol/v1/session-setup).
The list is empty for a node without servers. A retry or clarification that
loads the session sends the node's list again. Each STDIO server receives its
own environment and each HTTP server receives its own headers. The worker
resolves secrets in memory. Server settings never become agent launch arguments,
agent environment overrides or workspace configuration files.

The worker resolves STDIO commands to absolute paths. For a server with its
own working directory, it uses `/usr/bin/env -C` to change the directory for
that child only. Unsupported connection options fail the attempt before the
prompt. A node requiring HTTP needs an agent that advertises HTTP MCP support.

The worker applies MCP startup defaults only to Run processes, after the
`local` or `profile` environment is prepared. These defaults apply even if
the first node has no MCP servers, since a later node can reuse the process.
Assistant, model discovery, diagnostics and Final Judge keep their own settings.

- Qwen receives `QWEN_CODE_LEGACY_MCP_BLOCKING=1`. During `session/new` and
  `session/load` it waits for MCP discovery so the model can see the tools in
  the first request.
- Codex receives `mcp_optional_startup_grace_ms: 0` in `CODEX_CONFIG` unless
  Runtime settings already specify a value. Zero lets each server use its
  startup timeout. A positive value sets a shared grace period in milliseconds.
- GigaCode calls `waitForMcpReady()` and refreshes the tool list before the
  first model request. It needs no Qwen flag.
- Claude's SDK waits for the servers passed in `options.mcpServers`.

An agent may continue without a failed or timed-out server only if the
platform still has time left. Waiting for MCP does not extend
`runtime.ai_timeout_seconds` or the remaining active attempt budget.
For example, a 15-second MCP startup can cause `session/new` to fail with
`ACP_TIMEOUT` at 10 seconds. If session resume permits a retry and the
attempt still has time, the worker can send another `session/new` with the
same server list while the original request is still finishing. Once the
worker has a session ID, it retries with `session/load`.

A process can host separate sessions with different server lists. Adjacent
nodes sharing one session must use the same list because a live agent may
retain its original servers on `session/load`. Agent profiles can contribute
additional servers independently of the Run. Use a worker profile without
global MCP servers to keep those tools out of the session.

To check MCP startup with a real Qwen CLI, run the following from `backend/`
with Node.js and Qwen installed. The test uses a local model endpoint and
delayed STDIO servers. It checks the first model request on new and restored
sessions, process reuse and the platform timeout during MCP startup.

```sh
QWEN_TEST_CLI="$(command -v qwen)" ./gradlew :standalone:test --tests '*.AcpQwenMcpStartupTest' --rerun
```

## AI completion (ACP v1)

`session/prompt` returning `end_turn` does not by itself finish an AI node. The
runtime keeps the turn, callbacks, file listener and ACTIVE process until the
provider's completion contract confirms child work and parent result processing.
Only then are `done`, artifact validation, snapshots and node transitions allowed.
This also applies when the flow has no `subagent_refs` but the agent starts a child.
Ask Agent, chat and model discovery retain their own turn policies.

| Provider | Completion mechanism | Compatibility check |
| --- | --- | --- |
| Qwen / GigaCode | Poll `qwen/status/session/tasks`; require completed tasks and successful `_qwencode/end_turn` for background result processing | Status snapshot v1 is probed before model work; real Qwen 0.21.1 tested |
| Claude | Bridge holds the v1 prompt through subagents and parent continuation; do not advertise `backgroundSubagents` | `claude-agent-acp` name and version >= 0.59.0 |
| Codex | Negotiate `subagents: {}`, track standard nested `subagent_update` states, then finalize the parent in the same session | `codex-acp` name and version >= 2.6.0 |

Real checks cover Qwen 0.21.1 and Codex CLI 0.146.0 with codex-acp 2.6.0;
the remaining rows describe implemented protocol paths without real-provider
certification. See the [verification record](../../../openspec/changes/fix-acp-subagent-completion/verification.md)
for measured coverage. Older/incompatible bridges fail with
`ACP_COMPLETION_UNSUPPORTED` before starting the AI prompt. There is no automatic
fallback to unobserved completion and no ACP v2 negotiation in this change.

Unknown/running child states block completion; child errors, EOF, cancellation or
lost observability fail the attempt. Historical idle events during `session/load`
do not certify live completion. Unfinished or unconfirmed restored children cause
`ACP_COMPLETION_RESIDUAL_WORK` before another task is sent. Live state is retained
between attempts on the same connection. Qwen shell/monitor work in its registry
must finish; this strict path does not exempt long-lived workspace writers.

All `ACP_COMPLETION_*` failures prohibit automatic session-resume prompt replay.
The runtime stops the process tree before propagating an uncertain completion.
If termination cannot be confirmed, `ACP_COMPLETION_STOP_UNCONFIRMED` retains
the process slot and blocks further writes to the Run workspace. Worker startup
verifies the workspace binding and waits for confirmation that prior writers
have exited before admitting work. See the [operator recovery procedure](../../../deploy/k8s-split/README.md#наблюдение).

## AI clarification turns

When an AI node requests clarification, the runtime finishes the ACP turn under
the provider's completion contract, then records the question form and confirms
the exit of the ACP process before releasing the tick. When the queued answer gets an ACP slot, the
runtime loads the original session and sends the answer as the next prompt. Only
active turns consume the AI timeout budget.

An ACP timeout in a clarification reply turn keeps the error code
`ACP_TIMEOUT`. For an ordinary turn with `LOAD_SESSION`, the runtime records
`agent_session_load_failed` and reports `AGENT_SESSION_RESUME_FAILED` on a
timeout. This includes turns that use a shared Run session and turns after
rework with `resume_previous_session`. Flow retry rules match the reported code.

The 2026-11-22 real protocol check used Codex CLI 0.146.0 and
`@agentclientprotocol/codex-acp` 2.6.0 over ACP v1 with default TLS. The first process
wrote a synthetic question form and stopped. The second process loaded the same
session, received a one-word answer and wrote a file combining that answer with
the original prompt's nonce. Platform orchestration has separate integration and
Playwright coverage with scripted ACP responses.

Continuation requires a provider that restores sessions in a new process. The
real clarification check covers the Codex combination above. Other providers
require separate verification.

## Human-takeover completion

The API routes human-takeover completion to the Run owner. The owner serializes
Git operations on the Run and checks the owner generation and resource version
when committing the result. [Workspace and transition ownership](run_lifecycle/design.md#назначение-и-очередь)

Approval Git commits are idempotent within that serialized workflow. Each commit
ends with an exact `HGSDLC-Approval-Operation` trailer whose canonical value is
`<run-uuid>:<gate-uuid>:<takeover-session-uuid>` (ordinary non-takeover approval
uses `direct` as the final component). A takeover approval requires a valid
`takeover_session_id`. Before creating an approval commit, the runtime parses the
current HEAD trailers and reuses the actual HEAD SHA only when the operation value
matches exactly and the workspace is clean. During IDE fetch/reset retry, that
clean matching HEAD is preserved only when HEAD is the fetched commit or its
direct child. This lets repositories already committed before a database rollback
or a later multi-repository failure reuse their one approval commit while remaining
repositories continue normally. A different marker, newer fetched base, or new
workspace changes is not reused and produces a new approval commit.
