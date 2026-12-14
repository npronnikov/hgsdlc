---
# Claude Code bootstrap rules metadata.
# Used as editable bootstrap template before the generated repository rules section.
# Keep this block concise; the main guidance should live in the markdown sections.
name: <project-name>
scope: project-rules-bootstrap
target_agent: claude
runtime_file: CLAUDE.md
description: >-
  <what this repository does and when these repository instructions matter>
allowed-tools: <optional>
---

# Project bootstrap rules

## Project overview
- Describe the product area, architecture, and code ownership boundaries that matter most.
- Prefer concise repo-specific context over generic engineering advice.

## Commands
- List the commands for setup, local run, tests, lint, build, and debugging.
- Include the exact working directory for commands that are not run from the repo root.

## Implementation preferences
- State the coding style, layering rules, naming conventions, and preferred patterns.
- Call out which kinds of refactors are welcome and which should be avoided.

## Workflow
- Describe required habits such as planning, tests-first, focused diffs, or review checkpoints.
- State what evidence is required before claiming that work is complete.

## Constraints
- List forbidden actions, sensitive files, destructive commands, and approval requirements.
- Mention any areas where the agent must stop and ask instead of making assumptions.
