# External Gate Provider Options Implementation Plan

**Goal:** Show the providers registered in the backend in both the Flow editor and project adapter settings.

**Architecture:** Extend the existing provider registry to expose stable type and display-name metadata. An authenticated read-only endpoint returns the metadata. A shared frontend hook loads it for both selectors; the provider-specific YAML templates remain local to the settings screen.

**Tech Stack:** Spring Boot, JUnit 5, React, TypeScript, Vitest.

## Tasks

- [x] Add an integration test for `GET /api/external-gates/providers` covering authentication and registered Jenkins/GitLab options. Run it red.
- [x] Add provider metadata to the SPI and registry, then expose the endpoint. Run the backend test green.
- [x] Add frontend tests proving the Flow editor and project settings use API-returned options, including a list with only one provider. Run them red.
- [x] Add a shared provider-options hook and replace both hardcoded selector lists. Run frontend tests green.
- [x] Update stale Jenkins-only editor copy, then run backend tests, frontend tests, typecheck, and build.
