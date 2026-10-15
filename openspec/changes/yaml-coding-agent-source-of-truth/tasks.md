# YAML coding agent source of truth implementation plan

> Execution: implement inline using superpowers:executing-plans and test-driven-development.

**Goal:** add ACP integrations by descriptor alone.
**Architecture:** extend the existing descriptor; reusable format handlers remain Java; all agent-to-handler assignments live in YAML.
**Tech Stack:** Java 21, Spring Boot, JUnit 5, H2; existing React API consumers.
**Spec:** specs/coding-agent-catalog/spec.md and design.md.

## Global Constraints

Preserve uppercase DB values and saved-command precedence. No new dependency. Preserve the user's existing HTML edits. Work on the current feature branch as the requested continuation.

## Review Focus

Unknown formats and escaping paths must fail at startup; custom MCP paths must agree between preview and runtime; merge must preserve unrelated JSON keys; auth inheritance must preserve existing destination credentials; removed agents must still have readable raw logs. Cover each in focused tests below.

## 1. Descriptor and catalog

- [x] 1.1 Add failing YAML-only frontmatter and workspace-layout tests; extend CodingAgentCatalogProperties and AgentTemplateLoader validation/path accessors, then verify AgentTemplateLoaderTest and ConfiguredCodingAgentStrategyTest pass.
- [x] 1.2 Read frontmatter from descriptors, remove provider constants and obsolete workspace strategies/helpers, preserve JPA values, and verify catalog/provider/publication tests pass.

## 2. Reusable integrations

- [x] 2.1 Add failing YAML-only MCP runtime/preview and merge tests; select format handlers by descriptor, pass configured paths/arguments, replace fixed renderer key discovery, and verify MCP renderer/materializer/preview tests pass.
- [x] 2.2 Add failing custom process-environment/home/auth tests; implement descriptor-driven launcher setup, shared assistant workspace paths and derived private paths for git/bootstrap/code views, then verify ACP launcher, git-review and YAML-only tests pass.
- [x] 2.3 Add failing custom log/usage profile and unknown-agent fallback tests; select existing algorithms using descriptor formats and verify node-log and token-usage tests pass.

## 3. End-to-end configuration and verification

- [x] 3.1 Populate built-in YAML descriptors and document a complete new-agent example, supported formats, path defaults and saved overrides; verify YAML-only integration tests cover persistence, real file output, MCP preview and ACP fixture startup.
- [x] 3.2 Run full backend tests, frontend tests/typecheck, strict OpenSpec validation and git diff checks; review the final diff and record the evidence.
