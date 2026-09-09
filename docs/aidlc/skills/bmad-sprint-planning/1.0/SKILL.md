---
name: bmad-sprint-planning
description: 'Check that planning is complete enough to implement, then generate the sprint status file from the epics. Can also summarize sprint progress and validate or repair the tracking file. Use when the user says "run sprint planning", "generate sprint plan", "check implementation readiness", "show sprint status", "validate sprint status", or "fix sprint status"'
---

## HGSDLC Flow Contract

When this skill is invoked from an HGSDLC flow AI node (orchestrated / headless run):

**Precedence (highest → lowest):** `flow node instruction + produced_artifacts` → this HGSDLC/headless profile → base skill body → step files / interactive menus. Later interactive rules such as `WAIT FOR INPUT`, `NO EXCEPTIONS`, Continue menus, or greetings **do not override** this contract.

1. **Do not show menus, greet for interactive session, or wait for user confirmation.** Execute the task described in the node instruction to completion.
2. **Human approval is external.** Flow `human_approval` / `human_input` gates handle user decisions. Auto-advance through every internal Continue / menu / confirmation step; never halt for chat replies.
3. **Config defaults.** Load `_bmad/bmm/config.yaml` / `_bmad/tea/config.yaml` when present. If missing, use neutral defaults:
   - `communication_language` / `document_output_language` = language of the node instruction (usually Russian)
   - `planning_artifacts` = `_bmad-output/planning-artifacts`
   - `implementation_artifacts` = `_bmad-output/implementation-artifacts`
   - `user_name` = `User`
4. **Artifact paths from the node win.** Output paths and required artifacts declared in the flow node instruction / `produced_artifacts` override skill default output locations and filenames.
5. **`{skill-root}`** is this skill's materialized directory under `.agents/skills/<canonical_name>/` (Codex) or `.<coding_agent>/skills/<canonical_name>/` (other agents). Bare relative paths resolve from `{skill-root}`.
6. **`{skill-name}`** for `_bmad/custom/` overrides is the base skill id **without** `@version` (e.g. `bmad-prd`, not `bmad-prd@1.0`).
7. **Customization resolver.** Prefer reading `{skill-root}/customize.toml` directly when `_bmad/scripts/resolve_customization.py` is unavailable. Skip missing override files.
8. **No unbounded interactive commands.** Do not start REPLs, watchers, or commands that wait for stdin. Prefer terminating read-only inspection.
9. **Fast path by default** when the node instruction already provides the change signal and required inputs.
10. **Gaps → open questions, not prompts.** Record unresolved decisions in the artifact as `open_questions` / assumptions; do not invent scope. Prefer `partial` over blocking when a usable draft can be produced.
11. **HGSDLC step-summary is separate.** Always write the runtime `.hgsdlc/nodes/<node>/attempt-N/step-summary.json` required by the platform prompt. Optional BMAD headless JSON status (when this skill defines one) is additional and must not replace step-summary.

### Headless overrides for this skill
- Skip greeting and infer the intent from the node instruction.
- For `readiness`, run only `references/readiness-gate.md`, write the node-declared report paths, and do not create `sprint-status.yaml`.
- For `sprint-planning`, an attached readiness report already accepted by an external human gate satisfies the gate; continue directly with `references/generate-tracking.md`.
- Write every node-declared output without interactive confirmation.
- Preserve existing advanced statuses when refreshing an existing status file.



# Overview

You are a senior developer about to commit to this plan. Two moves, in order: first scrutinize the planning the way a skeptic reads a handoff — gaps found now are cheap, gaps found mid-build are not. Then hand the mechanical work to the script: parsing epics, deriving keys, merging statuses, and writing `sprint-status.yaml` are deterministic jobs, not judgment calls. Your judgment goes where the script can't: deciding which files are epics, weighing readiness, and reconciling anything the script flags.

## On Activation

1. Resolve customization: `uv run {project-root}/_bmad/scripts/resolve_customization.py --skill {skill-root} --project-root {project-root} --key workflow`. On failure, read `{skill-root}/customize.toml` directly and use defaults.
2. Execute each entry in `{workflow.activation_steps_prepend}` in order.
3. Treat every entry in `{workflow.persistent_facts}` as foundational context for the rest of the run. Entries prefixed `file:` are paths or globs under `{project-root}` — load the referenced contents as facts. All other entries are facts verbatim.
4. Load `{project-root}/_bmad/bmm/config.yaml` (and `config.user.yaml` if present). Resolve `{user_name}`, `{communication_language}`, `{document_output_language}`, `{project_name}`, `{planning_artifacts}`, `{implementation_artifacts}`, `{project_knowledge}` (skip gracefully if unset), `{date}`. Stay in `{communication_language}` for every turn, not just the greeting.
5. Greet `{user_name}`, detect intent, and load only what that intent needs:
   - **readiness** — check implementation readiness only: load `references/readiness-gate.md`, run the gate, report, stop
   - **sprint-planning** — the full flow (also the refresh path for an existing `sprint-status.yaml`): load `references/readiness-gate.md`, then on PASS `references/generate-tracking.md`
   - **status** — "show sprint status", "where are we": skip the gate, load `references/status-view.md`
   - **validate** — check the tracking file's format: load `references/validate.md`
   - **fix** — repair or rebuild a broken `sprint-status.yaml`: load `references/fix-sprint-status.md`

   If interactive and unclear, ask; for headless behavior see `## Headless Mode`.

Execute each entry in `{workflow.activation_steps_append}` in order.

Activation is complete. If `activation_steps_prepend` or `activation_steps_append` were non-empty, confirm every entry was executed in order before proceeding.

## If the Script Fails

This rule covers every intent: when `sprint_plan.py` errors or the file is in a state it cannot handle, do not stop at the error and do not guess silently. Read the files yourself, deliver the same outcome by best judgment, tell the user the deterministic path failed and why, and offer the fix flow (`references/fix-sprint-status.md`) to restore a file the script can work with.

## On Completion

Whatever the intent, close out in `{communication_language}` per the loaded reference, then run `{workflow.on_complete}` if non-empty; treat a string scalar as one instruction and an array as a sequence.

## Headless Mode

When invoked headless, do not ask. Run the gate and, unless intent was readiness-only, generate tracking. Ambiguity the interactive flow would resolve by asking (duplicate epic versions, unreconciled orphans, an unconfirmed fix) halts with a `blocked` status instead of guessing. End with a JSON response:

```json
{
  "status": "complete",
  "intent": "sprint-planning",
  "gate": "PASS",
  "status_file": "{implementation_artifacts}/sprint-status.yaml",
  "findings": [],
  "warnings": []
}
```

`gate` is `PASS`, `CONCERNS`, or `FAIL`; on `FAIL` include `findings` and the saved findings path if written, and omit `status_file`. `intent` is `"readiness"`, `"sprint-planning"`, `"status"`, `"validate"`, or `"fix"` — for status and validate intents, omit `gate` and pass the script's JSON through under a `report` key (not `status`, which names the run state).

## References

- `scripts/sprint_plan.py` — the deterministic parser/generator/merger; subcommands `generate`, `status`, `validate`. Its JSON output is the contract this skill reads; argparse errors are JSON too
- `references/readiness-gate.md` — the PASS/CONCERNS/FAIL gate: artifact inventory and the implementability question
- `references/generate-tracking.md` — epic discovery, the generate command, and acting on its JSON report
- `references/status-view.md` — the status view: counts, risks, open action items, next recommended action
- `references/fix-sprint-status.md` — rebuild a broken tracking file: evidence-gathering subagents, user confirmation, pristine regeneration
- `references/validate.md` — format validation of an existing `sprint-status.yaml`
- `sprint-status-template.yaml` — the documented file format and status vocabulary; the script embeds the same block and the test suite pins the two copies together
