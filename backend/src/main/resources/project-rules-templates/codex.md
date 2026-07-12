---
# Codex bootstrap rules metadata.
# Used as editable bootstrap template before the generated repository rules section.
# Keep this block minimal to avoid context bloat in AGENTS.md.
name: <project-name>
scope: project-rules-bootstrap
target_agent: codex
runtime_file: AGENTS.md
description: >-
  <what this repository does and the main execution constraints>
---

# Project bootstrap rules

## Project overview
- Describe the repository purpose, architecture, and the few constraints that most affect implementation.
- Keep this file minimal and repo-specific.

## Commands
- List the main commands for setup, local run, tests, lint, and build.
- Prefer exact commands over prose.

## Editing rules
- State file-editing conventions, layering boundaries, and any required implementation patterns.
- Mention whether the agent should preserve existing style, avoid broad refactors, or keep changes small.

## Validation
- State which checks must be run before completion and what counts as sufficient verification.
- Mention any required test scope for backend, frontend, or integration changes.

## Guardrails
- List prohibited actions, approval-sensitive operations, and high-risk areas of the repo.
- Keep only the rules that materially change agent behavior.
