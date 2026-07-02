# Run Team In Run Console Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Expose the owning team of a run from the backend and display it in the Run Console details panel instead of publish status.

**Architecture:** Extend runtime run responses with `team_id` and `team_name` resolved from the run's project, then switch the Run detail summary row to render team data from the runtime API. Keep persistence unchanged and derive team data at read time.

**Tech Stack:** Spring Boot, JUnit 5, React, Vitest, Testing Library

---

### Task 1: Backend runtime response

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`

- [ ] Add a failing controller test asserting `team_id` and `team_name` are present in `GET /api/runs/{id}`.
- [ ] Implement runtime response enrichment by resolving the run's project and team in the REST mapper.
- [ ] Re-run the focused backend test until green.

### Task 2: Frontend Run detail

**Files:**
- Create: `frontend/src/components/run/RunDetailView.test.jsx`
- Modify: `frontend/src/components/run/RunDetailView.jsx`

- [ ] Add a failing component test asserting the Run panel shows `Team` and the backend-provided team name.
- [ ] Replace the `Publish Status` summary row with a `Team` row backed by `run.team_name`.
- [ ] Re-run the focused frontend test until green.

### Task 3: Verification

**Files:**
- None

- [ ] Run the focused backend test command.
- [ ] Run the focused frontend test command.
- [ ] Report exact verification results.
