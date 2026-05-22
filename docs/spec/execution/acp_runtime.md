# ACP Runtime

The runtime launches coding agents through Agent Client Protocol (ACP). The existing
`runtime.agent_launch_command.<agent>` setting is still the editable command, but in
ACP mode it starts the ACP server process, for example `qwen --acp` or
`npx -y @agentclientprotocol/codex-acp`. Prompt text and model selection are sent
through ACP, not shell placeholders.

Runtime settings:

- `runtime.agent_launch_command.<agent>`: ACP server startup command for the selected agent.
- `runtime.ai_timeout_seconds`: timeout for one ACP prompt turn.
- `runtime.acp_idle_timeout_seconds`: time to keep an idle ACP process alive while a run waits at a human gate.
- `runtime.acp_max_live_processes`: maximum live ACP server processes in the current backend JVM.

`AcpProcessManager` is intentionally single-JVM scoped. Multi-instance runtime
deployment needs a future DB lease or distributed lock before sharing the live
process limit across backend instances.

Human-takeover completion uses the same documented deployment scope: a per-run
JVM lock serializes remote Git fetch/reset work through the final version-checked
database transaction. Multi-instance completion coordination likewise requires
the future DB lease or distributed lock before backend instances share run workspaces.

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
