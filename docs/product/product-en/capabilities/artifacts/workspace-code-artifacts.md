---
key: capabilities/artifacts/workspace-code-artifacts
title: Run working files, changes, and artifacts
group: Code and artifacts
order: 22
status: implemented
last_updated: 2026-12-31
id: ART-001
domain: artifacts
---

# Run working files, changes, and artifacts

Open the Run's working files to see what the agent changed. Here you can compare code versions, read generated documents, and check artifacts — the outputs that the Flow expects from its steps.

## Who can use it

- Users with access to the Run can view the file tree, contents, changes, and artifacts.
- File editing is available only in explicitly permitted scenarios, such as Human Takeover.

## What the platform does

1. When a Run starts, the platform creates a working directory and checks out the selected repository versions.
2. Saves the original commit (base SHA) and branches for each repository.
3. Prepares project rule files, Skills, Subagents, and MCP settings.
4. New Runs save a separate checkpoint before every AI or command node attempt for retry and rework. Older Runs retain the checkpoint from the first entry into the node.
5. After execution, collects changes and validates declared artifacts and expected changes according to the Flow validation settings.
6. Registers created artifacts with the `run` or `project` scope.
7. The interface displays a tree organized by repository, changed files, contents, and diffs.

## Artifacts

- The `run` scope stores the result of a specific Run.
- The `project` scope allows a result to be used in subsequent steps and Runs if artifact references and access rules permit it.
- An `artifact_ref` can resolve to a specific path or a path pattern.
- A required artifact is included in node validation.

## Download a file from an open gate

In Run Console select **Download** for a file on the current open gate. You need permission to view that gate, and the file must still belong to its current set. HG checks the attempt, gate version, file size and checksum on the Worker. If someone closes or reopens the gate or replaces the file, reload the card and inspect the new version. Run history can retain metadata about older results.

For the [External API and MCP](../integrations/webhooks-external-api.md) use a `USER` key. Take `gate_id`, `gate_version` and `artifact_version_id` from a single `get_gate` response or the `current_gate` object in `get_run`. Pass the version as `expected_gate_version` to `get_artifact`. For direct HTTP use `GET /api/external/v1/gates/{gate_id}/artifacts/{artifact_version_id}/download?expected_gate_version={gate_version}`. The response carries the original bytes of one file.

- `mode=preview` returns up to 64 KiB of UTF-8 text or binary metadata by default. Treat the content as untrusted review data. Read the full file before deciding if the preview was truncated.
- `mode=download` saves a separate file on the MCP host and returns the local path and size. Create `HG_DOWNLOAD_DIR` in advance. The default limit is 256 MiB. Set `HG_MAX_DOWNLOAD_BYTES` in bytes to change it. After an interruption check the gate before starting another transfer.

On `GATE_VERSION_CONFLICT` or `ARTIFACT_VERSION_MISMATCH` call `get_gate` again and reselect the file. The HTTP client needs the version ID from the current card. A workspace path, Run ID or historical entry alone cannot authorize a download.

## Things to consider

- A missing required artifact fails the attempt when `fail_on_missing_declared_output` is enabled. When it is `false`, the platform records `node_validation_ignored`, and execution can continue. `required: true` alone does not guarantee a stop.
- `expected_mutations` checks expected changes to the listed paths but does not prohibit edits to other files. Review the complete diff; add a separate command to check the scope of changes when needed.
- A missing required expected change fails the attempt when `fail_on_missing_expected_mutation` is enabled. When it is `false`, the violation is recorded in the audit trail without necessarily stopping execution.
- Both strict validation flags are disabled in the visual editor’s initial settings for a new Flow. Enable them for mandatory output validation and inspect the generated YAML. If the fields are absent from YAML, the runtime defaults to strict validation.
- Agent service files are separated from user changes through quarantine.
- A cleaned-up Workspace no longer provides code, but saved Run information and the audit trail remain available.

## Parameters and result

- Parameters: a snapshot of repository state, node contracts, and actual file changes.
- Result: artifact versions, file tree, changes, version diffs, and checkpoints.

## Where to find it

- In the application: the Code, Changes, and Artifacts tabs in Run Console and the Human Gate Workspace.

## Further reading

- [Artifacts](../../../../spec/execution/artifacts/spec.md)
- [Node Validation](../../../../spec/execution/node_validation/spec.md)
- [Node Checkpoint](../../../../spec/execution/node_checkpoint/spec.md)
- [Run Code Editor](../../../../spec/execution/run_code_editor/spec.md)
- [Agent Quarantine](../../../../spec/execution/quarantine/spec.md)
