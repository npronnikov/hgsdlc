# ACP completion verification — 2026-11-14

## Before the fix

The internal-browser run of `acp-subagent-wait-qwen@0.1`, ID
`0b068b7b-2b02-4d88-bb68-02f024ea8fe6`, reported Completed; `wait-workers` reported
Succeeded after 36 seconds. Neither delayed worker file nor the parent file
existed. The parent promised to wait and the log immediately ended in
`done: end_turn`. This reproduced TP-003 with Qwen 0.21.1 and GLM-4.7(anthropic).

## Real Qwen after the fix

Executed `AcpRealQwenCompletionTest` against the real `qwen --acp` process, using
the two agent definitions created through the UI. The test uses a separate
temporary workspace and the actual modified ACP connection/file listener. It
does not run the platform's REST orchestration or its artifact validator.

```sh
cd backend
HGSDLC_QWEN_REPRO_SOURCE=/private/tmp/workspace/0b068b7b-2b02-4d88-bb68-02f024ea8fe6 \
HGSDLC_QWEN_REPRO_ALLOW_INSECURE_TLS=true \
JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
./gradlew test --tests 'ru.hgd.sdlc.adapters.plugin.agent.acp.*' \
  --tests 'ru.hgd.sdlc.assistant.AssistantStreamHandlerTest' -PskipFrontend=true
```

Result: BUILD SUCCESSFUL; real Qwen test passed in 151.474 seconds. Evidence:

| Event | UTC |
| --- | --- |
| `acp-alpha.txt`, containing ALPHA_DONE | 15:17:35.276 |
| `acp-beta.txt`, containing BETA_DONE | 15:18:19.875 |
| `acp-parent.txt`, containing both results and PARENT_DONE | 15:18:39.751 |
| Completion barrier passed and `done: end_turn` recorded | 15:18:44.501 |

Workspace:
`/private/var/folders/bs/40t9w7xx0wv4mzkstnrdl2640000gn/T/hgsdlc-qwen-completion-1787711557986118629`.
The test asserts all file contents and parent modification time after both workers.
The log contains two `Agent` tool calls and exactly one `done` event.
Materialized provider settings are removed during teardown; secrets are not copied
into this record. No MCP bulk approval command was used.

The configured model endpoint initially failed TLS verification, including with
system CAs enabled. The user explicitly authorized disabling verification for this
one isolated test. That override was applied only to its child Qwen process; the
test is opt-in and does not alter runtime defaults. A failed earlier attempt also
exposed macOS `/var` versus `/private/var` path aliases; the test now uses a canonical
workspace. Concurrent Gradle runs caused a class-output cleanup race during an
earlier attempt; all subsequent builds were run sequentially.

## Regression coverage

Wire fixtures run entirely in Java (`CompletionTestProcess`), without Python or
model credentials. They exercise early parent responses, staggered/nested children,
late file callbacks, parent finalization, successful Claude synchronous completion,
incompatible OpenCode, EOF, cancellation after the response, timeouts, state patches,
historical idle replay, and prohibition of unsafe automatic retries. Process tests
cover forced descendant termination and retained workspace/slot on unconfirmed stop.
Application tests preserve completion error codes on loaded sessions and prevent
flow retry from replaying uncertain work.

Final focused command:

```sh
cd backend
JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
./gradlew test --tests 'ru.hgd.sdlc.adapters.plugin.agent.acp.*' \
  --tests 'ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest' \
  --tests 'ru.hgd.sdlc.runtime.application.RunStepServiceTest' \
  --tests 'ru.hgd.sdlc.assistant.AssistantStreamHandlerTest' -PskipFrontend=true
```

Result: 153 discovered, 152 passed, 1 opt-in real-Qwen test skipped, no failures.

Final full-suite command:

```sh
cd backend
JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
./gradlew test -PskipFrontend=true
```

Result: BUILD SUCCESSFUL in 2m 13s; 3230 discovered, 3185 passed, 45 skipped,
0 failures/errors. Skips: 42 PostgreSQL/Testcontainers cases, 2 GitVerse live
cases, 1 opt-in real-Qwen case. `git diff --check` passed.
Earlier runs exposed the new unknown-event deserialization path and an outdated
process mock that stayed alive even after force-kill; both were fixed. The final
run includes the full backend suite and architecture checks. Frontend code was
not changed.

## UI flow and coverage limits

Published through the internal browser: `acp-subagent-wait-qwen@0.3` with all three
required project artifacts and `fail_on_missing_declared_output: true`. The parent
instruction explicitly copies completed worker results into `main/` and writes
the parent result there. The published version passed the editor's validation.
This Qwen flow version has not yet been run on a restarted platform backend.
At the time of the initial Qwen check, only the isolated test used the fix.

Qwen 0.21.1 and the Codex combination below have real execution evidence.
GigaCode shares Qwen's protocol implementation and fixture scenarios. Claude and
OpenCode have implemented, compatibility-checked protocol paths with fixture
coverage and upstream source analysis. Their real CLI/model combinations were not
run in this environment. Do not describe the whole provider/version matrix as
real-provider certified.

No Playwright E2E regression suite was invoked and no screenshots were saved.
Existing edits to `docs/problems/acp-subagent-completion.md` and `docs/concepts/`
were preserved.

## Codex through the platform UI

On 2026-11-14, switched Runtime Settings to `codex` through the internal browser.
Created and published native TOML roles `acp-codex-alpha@0.1` (45 seconds) and
`acp-codex-beta@0.1` (90 seconds), plus `acp-subagent-wait-codex@0.1` with required
project artifacts `acp-alpha.txt`, `acp-beta.txt`, `acp-parent.txt` and
`fail_on_missing_declared_output: true`. Workers write directly under `main/`.

Launched through Run Launch: Browser QA 2026-11-11, `gpt-6.1-sol[low]`, No publication.
Run ID: `df0afe52-07a1-4522-abc8-3d849fa1c05b`.
Installed CLI: `codex-cli 0.146.0`; runtime log bridge:
`@agentclientprotocol/codex-acp@2.6.0`, negotiated ACP 1.

Root session `01a1daca-22db-7ed3-be4c-18fceee67cfa` spawned native roles alpha
at 16:00:57 UTC and beta at 16:01:02 UTC, then invoked `wait_agent` three times.
The two child session metadata records identify their parent and named roles;
no generic-worker fallback was needed.

| Event | UTC |
| --- | --- |
| Alpha output written | 16:01:47.807 |
| Beta output written | 16:02:38.444 |
| Parent output written, containing both results | 16:02:54.385 |
| Barrier completed; one `done: end_turn` in the log | 16:03:04.844 |

UI outcome: `wait-workers` Succeeded in 2:23; terminal `done` Succeeded; run
Completed. All three artifact rows show `available`. The live log contains both
`[ACP completion] Waiting... provider=codex` and `Child work and parent processing
completed`, confirming this UI run used the fixed backend path. No backend restart
or runtime security overrides were performed during this Codex check.

This demonstrates the real parallel-worker/wait/finalization scenario. It does not
replace the protocol fixture that forces an early parent response, or certify all
Codex versions. Runtime remains selected as Codex as requested.
