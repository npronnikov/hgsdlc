# External Gate Review Fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Make schedule adapter changes explicit, warn about completion-mode changes, keep project adapter lists scoped during navigation, prevent duplicate token rotations, validate malformed schedule bindings, and localize new schedule controls.

**Architecture:** Keep project settings actions local to `ExternalGatesSection` and guard stale loads in `useExternalGates`. Treat an omitted binding map on schedule PATCH as preservation of the stored selection, while an explicit map requests validation/rebinding. The schedule form must require a deliberate replacement when its pinned adapter is no longer active. No adapter deletion or runtime mode-switch behavior changes are in scope.

**Tech Stack:** Spring Boot/Java 21, JUnit 5/MockMvc, React/TypeScript/Ant Design, Vitest, i18next.

---

### Task 1: Validate and preserve schedule binding maps in the API

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunScheduleCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScheduleServiceTest.java`
- Modify: `docs/user-guide/reference/api-and-webhooks.md`

- [x] Add a MockMvc case posting a complete schedule request with `external_gate_bindings: {"gate": null}`; assert HTTP 400 and `validation_error`.
- [x] Run `cd backend && ./gradlew test --tests 'ru.hgd.sdlc.runtime.RunScheduleControllerTest'` and confirm the new test fails with HTTP 500.
- [x] In `CreateRunScheduleCommand`, reject null or blank node IDs and adapter IDs with `ValidationException` before `Map.copyOf`; retain `null` for an omitted map so PATCH can distinguish omission from `{}`.
- [x] Add a service test with stored `{"gate":"jenkins@old"}` and an update command whose binding map is null; capture the map passed to `externalGateBindings.resolve` and assert it contains the stored ID. Test that an explicit empty map still reaches `resolve` as empty.
- [x] In `RunScheduleService.create`, pass `Map.of()` for an omitted map; in `update`, pass the stored map only when the command map is null. Keep the existing project/flow validation in `resolve`.
- [x] Re-run both focused test classes; document that POST omission auto-selects a sole adapter, PATCH omission preserves current choices, and explicit `{}` recomputes choices.

### Task 2: Require an explicit replacement for an unavailable pinned adapter

**Files:**
- Modify: `frontend/src/domains/runtime/schedule/ui/ScheduleExternalGateBindings.tsx`
- Modify: `frontend/src/domains/runtime/schedule/ui/ScheduleExternalGateBindings.test.tsx`
- Modify: `frontend/src/domains/runtime/schedule/hooks/useScheduleList.ts`
- Test: `frontend/src/domains/runtime/schedule/schedule.test.tsx`

- [x] Add a component test: editing a schedule pinned to `jenkins@old` while `jenkins@new` is the sole active option must leave the form choice empty, show a warning naming the unavailable ID, and leave the select enabled. A new schedule still auto-pins the sole active adapter.
- [x] Run `cd frontend && npm test -- src/domains/runtime/schedule/ui/ScheduleExternalGateBindings.test.tsx` and confirm the edit case fails.
- [x] In the preflight effect, auto-fill a sole adapter only for a new binding; when editing the same flow and a stored ID is unavailable, clear that node's choice and present the replacement warning. In `submitSchedule`, reject a missing/invalid choice for an existing pinned node instead of falling back to the sole active adapter.
- [x] Add a hook/API regression case showing an unrelated schedule edit cannot send a replacement adapter until the operator selects it, then run the focused schedule tests.

### Task 3: Ignore stale project reloads

**Files:**
- Modify: `frontend/src/domains/project/settings/hooks/useExternalGates.ts`
- Modify: `frontend/src/domains/project/settings/hooks/useExternalGates.test.tsx`
- Modify: `frontend/src/domains/project/settings/ui/ExternalGatesSection.tsx`

- [x] Add a hook test that saves project A's old `reload`, switches to B, resolves B's list, then calls A's reload; assert A's API is not called again and B's adapters stay visible.
- [x] Run `cd frontend && npm test -- src/domains/project/settings/hooks/useExternalGates.test.tsx` and confirm it fails.
- [x] Track the currently rendered project ID in the hook; an old `reload` must return before incrementing the generation or clearing state. Guard application of in-flight results with both generation and project ID. After delayed toggle/delete mutations, skip the old project's reload when the component now shows another project.
- [x] Re-run the focused hook and section tests.

### Task 4: Warn on mode changes and serialize token rotation in the UI

**Files:**
- Modify: `frontend/src/domains/project/settings/ui/ExternalGatesSection.tsx`
- Modify: `frontend/src/domains/project/settings/ui/ExternalGatesSection.test.tsx`
- Modify: `frontend/src/shared/i18n/locales/en.json`
- Modify: `frontend/src/shared/i18n/locales/ru.json`

- [x] Add a section test that changes an existing adapter from CALLBACK to POLLING and sees a localized warning about in-flight gates reaching their timeout; do not block save. Add a deferred rotation test: two quick clicks issue exactly one request and the button stays disabled/loading until it settles.
- [x] Run `cd frontend && npm test -- src/domains/project/settings/ui/ExternalGatesSection.test.tsx` and confirm both new cases fail.
- [x] Show a warning `Alert` only when editing and the selected mode differs from the saved mode. Add an immediate per-adapter in-flight guard plus loading/disabled button state around rotation; clear it in `finally`.
- [x] Re-run the focused section test.

### Task 5: Localize schedule External Gate controls

**Files:**
- Modify: `frontend/src/domains/runtime/schedule/ui/ScheduleExternalGateBindings.tsx`
- Modify: `frontend/src/domains/runtime/schedule/hooks/useScheduleList.ts`
- Modify: `frontend/src/domains/runtime/schedule/ui/ScheduleExternalGateBindings.test.tsx`
- Modify: `frontend/src/shared/i18n/locales/en.json`
- Modify: `frontend/src/shared/i18n/locales/ru.json`

- [x] Add a Russian-locale test asserting localized title, missing-adapter warning, choice validation text, sole-adapter note, and stale pinned-adapter warning.
- [x] Run the focused component test and confirm the new assertions fail on English literals.
- [x] Replace schedule gate literals with `t('schedule.externalGate…')` keys in both UI and submit errors; add matching English/Russian translations. Technical node IDs, adapter IDs, and provider types remain unchanged.
- [x] Run `cd frontend && npm test -- src/domains/runtime/schedule/ui/ScheduleExternalGateBindings.test.tsx` and confirm it passes.

### Task 6: Final verification

- [x] Run `cd backend && ./gradlew test`.
- [x] Run `cd frontend && npm run typecheck`.
- [x] Run `cd frontend && npm test`.
- [x] Run `cd frontend && npm run build`.
- [x] Run `git diff --check` and inspect `git status --short`; retain the pre-existing uncommitted test changes untouched.
