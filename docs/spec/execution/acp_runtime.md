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
