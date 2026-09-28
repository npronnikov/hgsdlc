---
key: capabilities/artifacts/workspace-code-artifacts
title: Run working files, changes, and artifacts
group: Code and artifacts
order: 22
status: implemented
last_updated: 2026-09-28
id: ART-001
domain: artifacts
---

# Run working files, changes, and artifacts

Open the Run's working files to see what the agent changed. Here you can compare code versions, read generated documents, and check artifacts — the outputs that the Flow expects from its steps.

## Who can use it

- Users with access to the Run can view the file tree, contents, changes, and artifacts.
- File editing is available only in explicitly permitted scenarios, such as takeover.

## What the platform does

1. When a Run starts, the platform creates a working directory and checks out the selected repository versions.
2. Saves the original commit (base SHA) and branches for each repository.
3. Prepares project rule files, Skills, Subagents, and MCP settings.
4. Saves a checkpoint before the first execution of an AI node; it may be reused during rework.
5. After execution, collects changes and checks their compliance with the contract.
6. Registers created artifacts with the `run` or `project` scope.
7. The interface displays a tree organized by repository, changed files, contents, and diffs.

## Artifacts

- The `run` scope stores the result of a specific run.
- The `project` scope allows a result to be used in subsequent steps and runs if artifact references and access rules permit it.
- An `artifact_ref` can resolve to a specific path or a path pattern.
- A required artifact is included in node validation.

## Things to consider

- A missing required artifact causes the attempt to fail with a validation error.
- A file change outside `expected_mutations` is handled according to the step contract and rework/retry mode.
- Agent service files are separated from user changes through quarantine.
- A cleaned-up workspace no longer provides code, but saved run information and the audit trail remain available.

## Parameters and result

- Parameters: a snapshot of repository state, node contracts, and actual file changes.
- Result: artifact versions, file tree, changes, version diffs, and checkpoints.

## Where to find it

- In the application: the Code, Changes, and Artifacts tabs in Run Console and the Gate workspace.

## Further reading

- [Artifacts](../../../../spec/execution/artifacts/spec.md)
- [Node Validation](../../../../spec/execution/node_validation/spec.md)
- [Node Checkpoint](../../../../spec/execution/node_checkpoint/spec.md)
- [Run Code Editor](../../../../spec/execution/run_code_editor/spec.md)
- [Agent Quarantine](../../../../spec/execution/quarantine/spec.md)
