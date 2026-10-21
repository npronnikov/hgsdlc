# Proposal

## Why

The commit created when a human starts takeover has a hard-coded message, while the project's publication and approval commits can already be customized. Project owners need the same control over the takeover snapshot commit in both Browser Editor and External IDE modes.

## What Changes

- Add a fifth project publication template for the takeover snapshot commit message. Load its packaged default from a resource file alongside the other four defaults and preserve the current message.
- Render that template when a takeover snapshot commit is needed in any takeover mode, giving it the same context roots the human-approval commit template receives plus a takeover root for the initiating user and comment.
- Include the new template in project settings, the publication-template API, persistence, validation, and restore-all behavior.
- Extend the unreleased publication-template table definition and require all five values in project template updates; no data migration or four-field API compatibility path is needed.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `project-publication-templates`: Expand the complete project template set to five and define takeover snapshot rendering and settings behavior.

## Impact

- Backend project template service, REST contract, database changelog, and takeover Git commit path.
- Frontend project settings editor, API types, and Russian/English localization.
- Developer onboarding documentation, which enumerates the project commit templates.
- Focused backend and frontend tests for the fifth field and takeover rendering.
