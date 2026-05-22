---
# Gigacode bootstrap rules metadata.
# Used as editable bootstrap template before the generated repository rules section.
# Keep metadata short; Gigacode primarily follows the markdown body below.
name: <project-name>
scope: project-rules-bootstrap
target_agent: gigacode
runtime_file: GIGACODE.md
description: >-
  <what this repository does and what the agent should optimize for>
---

# Project bootstrap rules

## Goal
- Describe what the agent should optimize for in this repository.
- Mention the preferred balance between speed, safety, refactoring, and delivery.

## Repository context
- Summarize the architecture, key directories, and important domain boundaries.
- Include only facts that change implementation decisions.

## Commands
- List the main build, test, lint, and run commands.
- Prefer copy-pasteable commands with working directories when needed.

## Working agreement
- State coding conventions, review expectations, and editing constraints.
- Mention any required workflow such as design-first, TDD, or mandatory verification.

## Guardrails
- List prohibited actions, risky areas, and operations that need explicit approval.
- Keep this section short and operational.

## Definition of done
- State what must be verified before the agent can declare the task complete.
