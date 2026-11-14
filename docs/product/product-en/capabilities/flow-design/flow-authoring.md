---
key: capabilities/flow-design/flow-authoring
title: Visual and YAML Flow editing
group: Flow design
order: 15
status: implemented
last_updated: 2026-11-14
id: FLW-001
domain: flow-design
---

# Visual and YAML Flow editing

Build a development process from steps: ask an agent to change code, add a validation command, and include human approval. Work with the graph visually or in YAML — these are two representations of the same Flow.

## Who can use it

- `ADMIN` and `FLOW_CONFIGURATOR` can create and modify Flows.
- `PRODUCT_OWNER` can view an available Flow without saving changes.

## How it works

1. Create a Flow or open a draft version.
2. Add steps from the library and connect them with transitions.
3. For an AI node, configure the instruction, model, Skill, Subagent, MCP references, expected artifacts, and changes.
4. Add approvals, validation commands, and branches based on results.
5. Switch between the graph and YAML — the editor keeps both representations synchronized.
6. Fix any errors found and save the draft.
7. Test the Flow in debug mode, then publish its version.

## Key rules

- Node IDs must be unique within a Flow.
- Transitions must reference existing steps.
- Loops are limited by `max_loop_count`.
- Flows for multiple repositories use short names (aliases). Map them to project repositories when launching a Run.
- Skill, Subagent, and MCP references must resolve to valid versions or configurations.

To organize a large graph, declare `groups` with an `id` and `title` in the
Flow YAML, then set `group_id` on their nodes. Groups can be collapsed in the
editor, Flow Debug, and Run Console. They only change how the graph is shown;
node transitions work as before. Group nodes must form one continuous linear
chain of primary transitions. Group IDs must be unique, and each `group_id`
must refer to an existing group.

For environment inputs, add `env_fields` with a `key`, visible `title`, and
optional `hint`. The launch, Flow Debug, and schedule forms show the title
and hint while storing the value under its key. Keys cannot be blank or
duplicated.

To stop when required outputs are missing, enable `fail_on_missing_declared_output` and `fail_on_missing_expected_mutation` in the Flow settings. Both switches are off in the initial form for a new Flow; setting `required: true` on an artifact or change does not replace these settings. `expected_mutations` describes expected changes and does not prohibit edits to other files; see [validation details](../artifacts/workspace-code-artifacts.md).

## Things to consider

- Inconsistent YAML and graph representations cannot be saved as a valid Flow.
- Schema, transition, and contract errors are displayed before launch.
- An unsaved draft may be lost when you close or reload the page; save your changes before leaving.

## Parameters and result

- Parameters: Flow description, graph/YAML, node settings, and catalog references.
- Result: a saved draft version ready for debugging or publication.

## Where to find it

- In the application: `/flows/create`, `/flows/{flowId}`.

## Further reading

- [Catalog](../catalog/catalog-items.md)
- [Validation and debugging](flow-validation-debug.md)
- [Runtime Variables](../../../../spec/execution/runtime_variables/spec.md)
- [Node Validation](../../../../spec/execution/node_validation/spec.md)
