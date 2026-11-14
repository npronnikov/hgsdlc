# ACP subagent completion

## Reproduction (2026-11-14)

Created through the internal browser: published Qwen subagents `acp-wait-alpha@0.1`
(45-second delay), `acp-wait-beta@0.1` (90-second delay), and flow
`acp-subagent-wait-qwen@0.1`. Run `0b068b7b-2b02-4d88-bb68-02f024ea8fe6`
on Browser QA 2026-11-11, GLM-4.7(anthropic), no publication, reached Completed
with wait-workers Succeeded in 36 seconds. Neither worker output nor parent
output existed at 14:56:13 UTC. The log ended with the parent's promise to wait,
then `done: end_turn`. Completed Agent tool calls represented background dispatch,
not completed worker execution. Product defect TP-003 reproduced.

## Implementation plan

1. Keep ACP v1. Introduce a per-attempt completion barrier before runtime returns;
   callbacks, log listener and ACTIVE process remain available throughout it.
2. Qwen/GigaCode share a provider: query `qwen/status/session/tasks` before prompt
   and after its response; track task generations, nested work, notifications and
   `_qwencode/end_turn`. Wait for each background result to be processed, not just
   for task status to become completed. Do not send a competing prompt.
3. Codex: negotiate standard subagents; track associations and nullable state
   patches, reject unknown activity, retain child callbacks. After late children
   finish, ask the parent to finalize in the same session, within the same deadline.
4. Claude: preserve v1 bridge hold (do not advertise backgroundSubagents), validate
   bridge compatibility and successful stop reason. OpenCode: negotiate the new
   `opencode/child-session-updates` capability and consume
   `opencode/session/child_update` terminal statuses, including nested children.
   Its bridge retains a subscription after the prompt response and submits the
   finalization prompt using native `delivery: steer` in the same session.
   Older bridges exposing only child metadata fail before model work. Full
   real-provider certification remains a separate evidence gate.
5. Abort/EOF/timeout wake the barrier, stop the process before returning an error,
   and never retry an uncertain completion by replaying the original task.
6. Add protocol tests for early parent response, staggered/nested/reused children,
   finalization, errors, missing observability, cancellation, EOF and deadline.
   Re-run the real Qwen scenario and backend regression tests. Document actual
   provider coverage and limitations; do not count fixtures as real CLI validation.

## Sources

- Installed Qwen 0.21.1: `acp-integration/session/tasksSnapshot.ts`, notification
  queue and `_qwencode/end_turn` in the shipped acpAgent bundle.
- https://github.com/agentclientprotocol/codex-acp/blob/main/docs/subagent-sessions.md
- https://github.com/agentclientprotocol/claude-agent-acp/blob/main/docs/air-extensions.md#background-subagents
- https://opencode.ai/docs/cli/acp/#child-sessions
- OpenCode source contract (newer than the child-metadata-only documentation),
  revision `d759c548aab33a7a6f5171cbeab40a59e91d90aa`, CLI package version 2.3.0:
  https://github.com/anomalyco/opencode/tree/d759c548aab33a7a6f5171cbeab40a59e91d90aa/packages/cli/src/acp

ACP v2 migration is not needed to fix the currently negotiated v1 execution path.

## Artifact validation follow-up

At the user's request, `acp-subagent-wait-qwen@0.3` was edited and published through
the internal browser. All three outputs (`acp-alpha.txt`, `acp-beta.txt`,
`acp-parent.txt`) are `required: true`, `scope: project`; the flow sets
`fail_on_missing_declared_output: true`. Version 0.1 remains the original
reproduction of false success without declared outputs. Artifact validation is
additional evidence, not a replacement for the completion barrier.
Version 0.3 aligns the instruction with project scope (`main/`): after both workers
finish, the parent copies their workspace-root files to `main/` without changing
their contents and writes `main/acp-parent.txt`. Version 0.2 had the declarations
but still instructed the parent to leave outputs at the workspace root.
