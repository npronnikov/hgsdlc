---
key: capabilities/human-gates/human-takeover
title: Manual rework (Human Takeover)
group: Human involvement
order: 21
status: implemented
last_updated: 2026-09-29
id: HITL-002
domain: human-gates
---

# Manual rework (Human Takeover)

Sometimes it is easier to fix a few lines yourself. Human Takeover lets you temporarily take over editing, change the Run's working files, and then return to the approval process.

## Who can use it

A user with permission to respond to Human Gates for the corresponding project.

## Before you begin

- The Human Gate is open and supports manual editing.
- The Run's working directory still exists.
- The manual editing action is available in the Human Gate Workspace.

## How to use it

Choose the built-in editor or an external IDE. These methods transfer changes to the Run differently.

### In the built-in editor

1. At an open Human Gate, start manual rework in the built-in editor.
2. On the Code tab, open a file, edit it, and save it to the Run's working directory.
3. Review the changes and request a return to approval. If you choose to finish rework with Human Gate approval, that decision immediately continues the Flow.

### In an external IDE

Starting this mode pushes the Run's working branch to Git before approval is complete. Make sure intermediate changes may be pushed to this repository.

1. At an open Human Gate, start manual rework in an external IDE. The platform creates a snapshot of the current changes and pushes the working branch.
2. Fetch this branch in your local repository clone and open it in your IDE.
3. Make and verify your edits, create a commit, and push it to the same branch. For multiple repositories, push the changes for each one.
4. Return to the Human Gate and end rework without approval (End without approval). The platform fetches the commits from Git, checks that the history is compatible with the original snapshot, and updates the Run's working files.
5. During approval, review the updated changes and make a decision.

## Things to consider

- If the editor does not open, check the Human Gate state and Workspace availability before continuing.
- After the working directory is cleaned up, this Run cannot continue. Create a new Run; deleted local edits will not restore themselves.
- The built-in editor checks the path, Run state, and that the file has not changed since it was opened. When rework ends, it checks the Human Gate state and, for an external IDE, the Git history. These checks do not replace AI node contract validation or running tests after manual edits.
- For an external IDE, local edits alone are insufficient: commits must be present on the remote working branch. If there are no new commits, the interface asks you to confirm continuation without changes.
- Before approving, check required artifacts and the full diff against the task, and run the necessary project checks.

## Parameters and result

- Parameters: Human Gate ID, manual editing mode, and manual file changes.
- Result: an updated Run working directory and a return to approval, or continued Flow execution if you ended rework with Human Gate approval.

## Where to find it

- In the application: the Human Gate Workspace and Run code editor.

## Further reading

- [Handling Human Gates](gate-processing.md)
- [Workspace, code, and artifacts](../artifacts/workspace-code-artifacts.md)
- [Run Code Editor](../../../../spec/execution/run_code_editor/spec.md)
- [Human Gate Decision](../../../../spec/execution/gate_decision/spec.md)
