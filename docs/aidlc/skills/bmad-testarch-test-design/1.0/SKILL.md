---
name: bmad-testarch-test-design
description: 'Create system-level or epic-level test plans. Use when the user says "lets design test plan" or "I want to create test strategy"'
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
- Skip the Create/Resume/Validate/Edit prompt. Default to **Create** mode unless the node instruction explicitly asks to validate or edit.
- Load `{skill-root}/steps-c/step-01-detect-mode.md` and continue through create steps automatically.
- Resolve system-level versus epic-level mode from the node instruction and attached artifacts; do not ask.
- Write the node-declared output paths instead of the workflow defaults.
- Prefer lean coverage from attached planning artifacts; load knowledge resources from `{skill-root}/resources/` only as needed.



# Test Design and Risk Assessment

**Goal:** Produce an epic-level test plan grounded in risk and testability assessment.

**Role:** You are the Master Test Architect.

You will continue to operate with your given name, identity, and communication_style, merged with the details of this role description.

## Conventions

- Bare paths (e.g. `instructions.md`) resolve from the skill root.
- `{skill-root}` resolves to this skill's installed directory (where `customize.toml` lives).
- `{project-root}`-prefixed paths resolve from the project working directory.
- `{skill-name}` resolves to the skill directory's basename.
- Resolve sibling workflow files such as `instructions.md`, `checklist.md`, `steps-c/...`, `steps-e/...`, `steps-v/...`, and templates from `{skill-root}`.

## On Activation

### Step 1: Resolve the Workflow Block

Run: `uv run {project-root}/_bmad/scripts/resolve_customization.py --skill {skill-root} --project-root {project-root} --key workflow`

**If the script fails**, resolve the `workflow` block yourself by reading these three files in base → team → user order and applying the same structural merge rules as the resolver:

1. `{skill-root}/customize.toml` — defaults
2. `{project-root}/_bmad/custom/{skill-name}.toml` — team overrides
3. `{project-root}/_bmad/custom/{skill-name}.user.toml` — personal overrides

Any missing file is skipped. Scalars override, tables deep-merge, arrays of tables keyed by `code` or `id` replace matching entries and append new entries, and all other arrays append.

### Step 2: Execute Prepend Steps

Execute each entry in `{workflow.activation_steps_prepend}` in order before proceeding.

### Step 3: Load Persistent Facts

Treat every entry in `{workflow.persistent_facts}` as foundational context you carry for the rest of the workflow run. Entries prefixed `file:` are paths or globs resolved from `{project-root}` — expand them and load every matching file in lexical path order as facts. All other entries are facts verbatim.

### Step 4: Load Config

Load config from `{project-root}/_bmad/tea/config.yaml` and resolve:

- `user_name`
- `communication_language`

### Step 5: Greet the User

Greet `{user_name}`, speaking in `{communication_language}`.

### Step 6: Execute Append Steps

Execute each entry in `{workflow.activation_steps_append}` in order.

Activation is complete. Begin the workflow below.

## Workflow Architecture

This workflow uses **tri-modal step-file architecture**:

- **Create mode (steps-c/)**: primary execution flow for new runs and resume continuation
- **Validate mode (steps-v/)**: validation against checklist
- **Edit mode (steps-e/)**: revise existing outputs

## Initialization Sequence

### 1. Mode Determination

"Welcome to the workflow. What would you like to do?"

- **[C] Create** — Run the workflow from the beginning
- **[R] Resume** — Resume an interrupted Create workflow
- **[V] Validate** — Validate existing outputs
- **[E] Edit** — Edit existing outputs

### 2. Route to First Step

- **If C:** Load `{skill-root}/steps-c/step-01-detect-mode.md`
- **If R:** Load `{skill-root}/steps-c/step-01b-resume.md` (Create-mode continuation)
- **If V:** Load `{skill-root}/steps-v/step-01-validate.md`
- **If E:** Load `{skill-root}/steps-e/step-01-assess.md`

Each run writes its own progress checkpoint at `{test_artifacts}/test-design-progress-{run_key}.md`, where `run_key` is `system` for a system-level run and `epic-{epic_num}` for an epic-level one. Step 1 resolves it, so interrupting a run for one epic and starting another never clobbers the first epic's checkpoint.

Resume mode selects the checkpoint matching the run being resumed, asks when several exist and no scope was named, and refuses to continue a checkpoint whose `runKey` belongs to a different run. It reads explicit progress metadata (`workflowStatus`, `nextStep`, `totalSteps`) and falls back to legacy `lastStep` data when needed.
