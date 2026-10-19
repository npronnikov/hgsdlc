# Tasks

## 1. Stable command directory

- [ ] 1.1 Add failing regressions in CommandNodeExecutionServiceTest for template values containing JSON `Repository: main\nFile:`, literal `main/`, Windows-style paths and `.hgsdlc/`; verify that command data survives unchanged and cwd remains project root. Include controls for static workspace references, multirepository, command_spec precedence and summaries changing between attempts; run the focused class and observe failures caused by the current selector.
- [ ] 1.2 Select cwd from the original executable command/snapshot before rendering and pass that Path unchanged into execution; add working_directory to command_invocation_started from the same Path. Verify the regressions and existing static-path tests pass and audit records the actual directory without full script content.
- [ ] 1.3 Document stable cwd rules, static-reference compatibility and explicit cd/absolute paths for intentional dynamic routing in ru/en flow-authoring documentation; verify both descriptions agree with the unit-test cases and product documentation build/test passes.

## 2. Automatic Rework integration

- [ ] 2.1 Add a runtime integration regression using H2, local Git and real command execution for prepare → approval → initial REWORK → QA/SA REWORK → prepare attempt2 → new approval gate, parameterized for Keep/Discard. Include attributed code/general discussions and JSON-escaped `Repository: main\nFile:` data; verify the old gate is REWORK_REQUESTED, the second command succeeds, required calculator.js changes inside main, no stray copy appears in run root, the new gate ID differs and old history remains accessible. Observe failure before the fix and success after it.
- [ ] 2.2 Verify replaying the original final reviewer request does not rerun the command or apply another transition, and add a control where a command truly leaves the required file unchanged and still fails NODE_VALIDATION_FAILED. Run this integration class and GateReviewFinalizationTest; update the manual role-review testing guide with these observable outcomes and the original failure diagnosis.

## 3. Integration verification

- [ ] 3.1 Run the full backend suite (`cd backend && ./gradlew test`), product documentation build/test, `openspec validate fix-command-rework-working-directory --strict` and `git diff --check`; record commands/results and resolve failures before marking the change complete. Do not reset, edit or retry the reported live run as part of verification.
