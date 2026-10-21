# Tasks

## 1. Persist and expose the fifth project template

- [x] 1.1 Add `runtime/takeover-snapshot-commit-message-template.md` and the fifth column to the unreleased `106-project-publication-templates.sql` table definition; verify schema tests cover the five-column table and no new changeset or data backfill is added.
- [x] 1.2 Extend the entity, result, template service, and REST response to return five values and five default flags; verify default, stored, save, reset, and syntax validation with focused backend tests.
- [x] 1.3 Extend the REST update contract to require all five template fields; verify controller tests reject a missing, null, or blank fifth value and authorization remains unchanged.

## 2. Render takeover snapshot messages

- [x] 2.1 Resolve and render the effective takeover template once before snapshot Git mutations when any repository is dirty, passing the rendered message to the Git service; verify unit tests cover both takeover modes, multiple repositories, no-dirty-repository behavior, and render failure.
- [x] 2.2 Remove the hard-coded takeover message builder from the commit path while keeping commit and push ordering; verify Git service tests assert the exact message argument and that the file-backed packaged default reproduces the existing subject and optional trailers.
- [x] 2.3 Give the takeover template the same context roots as the human-approval commit template plus the `takeover` root; verify a unit test renders run, environment, step-context, and gate values from one takeover template.
- [x] 2.4 Determine repository dirtiness once per repository in the orchestration so the Git service neither repeats `git status` nor receives an absent message; verify tests assert one status call per repository and that a missing message is rejected before any Git command.

## 3. Edit and reset all five templates in project settings

- [x] 3.1 Add the fifth API payload field, form field, default flag, and editor; verify frontend tests cover load, save, restore, and preservation of newer edits after stale responses.
- [x] 3.2 Add Russian and English labels, variable guidance, and five-template restore confirmation; verify localization keys exist in both languages and the settings UI test asserts the scope of the confirmation. The section-level root list separates shared roots from the approval-only and takeover-only ones.
- [x] 3.3 Add the takeover snapshot commit template to the developer onboarding list of project templates.

## 4. Integration checks

- [x] 4.1 Run the focused backend tests, full backend suite, frontend tests, and frontend typecheck; record any failures and their cause before marking the change ready for review.
