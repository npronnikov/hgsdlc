# Spec Delta

## ADDED Requirements

### Requirement: Takeover snapshot commits use the project template
The system SHALL render the effective project takeover snapshot commit template when starting a human takeover creates a snapshot commit. The template SHALL support the same context roots as the human-approval commit template — `run`, `env`, `step.<node_id>.<field>`, `gate`, and `comment` — plus a takeover-specific `takeover` root carrying `takeover.username` and `takeover.comment`. The `takeover` values and `comment` MAY be absent.

#### Scenario: Browser Editor takeover has pending repository changes
- **WHEN** Browser Editor takeover starts and a repository has uncommitted changes
- **THEN** its snapshot commit uses the rendered effective project template

#### Scenario: External IDE takeover has pending repository changes
- **WHEN** External IDE takeover starts and a repository has uncommitted changes
- **THEN** its snapshot commit uses the rendered effective project template before the work branch is pushed

#### Scenario: No pending repository changes
- **WHEN** takeover starts and a repository has no uncommitted changes
- **THEN** no snapshot commit is created for that repository

#### Scenario: Packaged default is effective
- **WHEN** no project override exists and takeover creates a snapshot commit
- **THEN** the commit message is rendered from the packaged takeover snapshot template file
- **AND** that template preserves the existing default subject and optional initiator and comment trailers

#### Scenario: Optional context is absent
- **WHEN** a takeover snapshot template uses optional username or comment values and they are unavailable
- **THEN** the template can omit those parts without rendering an empty mandatory value

#### Scenario: Shared context roots are available
- **WHEN** a takeover snapshot template references a run, environment, step-output, or gate value
- **THEN** it resolves against the same context the human-approval commit template receives
- **AND** the project settings variable guidance names the roots the template can use

#### Scenario: Rendering fails
- **WHEN** the effective takeover snapshot template cannot produce a non-blank commit message
- **THEN** takeover start fails without creating a snapshot commit or pushing a branch for that attempt
- **AND** the gate remains available for a corrected retry

### Requirement: Project settings expose the takeover snapshot template
The project settings UI SHALL display and edit the takeover snapshot commit template alongside the publication and approval commit templates, including its default indicator and available variable guidance.

#### Scenario: Editor loads a project template set
- **WHEN** project settings load the effective template set
- **THEN** a fifth editor shows the takeover snapshot commit template and its default status

#### Scenario: User saves all templates
- **WHEN** an authorized user saves the project template editors
- **THEN** the takeover snapshot editor value is submitted with the other four values

## MODIFIED Requirements

### Requirement: Effective templates are resolved as one complete set
The system SHALL resolve the publication commit message, pull-request title, pull-request body, human-approval commit message, and takeover snapshot commit message from a single project override set or from the five packaged defaults. It SHALL NOT mix project values with defaults.

#### Scenario: Project has no stored override
- **WHEN** effective templates are requested for a project without a stored set
- **THEN** the system returns all five current packaged templates loaded from resource files
- **AND** all five default indicators are `true`

#### Scenario: Project has a stored override
- **WHEN** effective templates are requested for a project with a stored set
- **THEN** the system returns all five stored project values
- **AND** all five default indicators are `false`

#### Scenario: Packaged defaults change after a project save
- **WHEN** a project has stored a complete override set and the packaged defaults later change
- **THEN** the project continues to receive its complete stored set until that set is reset

### Requirement: Project overrides are stored durably with the project
The system SHALL persist at most one complete override set per project in the shared database. The set SHALL remain independent of the configured workspace root and SHALL be removed when the project is physically deleted.

#### Scenario: First full-set save
- **WHEN** a valid complete set is saved for a project without an existing override
- **THEN** exactly one project override set is created with all five values

#### Scenario: Subsequent full-set save
- **WHEN** a valid complete set is saved for a project with an existing override
- **THEN** the existing set is replaced with all five values
- **AND** no second set is created for that project

#### Scenario: Workspace root changes
- **WHEN** the configured workspace root changes after a project override is saved
- **THEN** effective-template reads continue to return the same stored project values

#### Scenario: Project is physically deleted
- **WHEN** a project record is physically deleted
- **THEN** its stored publication-template set is deleted with it

#### Scenario: Project is archived
- **WHEN** a project is archived without being physically deleted
- **THEN** its stored publication-template set is retained

### Requirement: Full-set saves are validated and atomic
The system SHALL require all five template values, reject blank or syntactically invalid templates, and persist no changes unless the complete set passes validation.

#### Scenario: Valid complete set
- **WHEN** an authorized user submits five non-blank templates with valid FreeMarker syntax
- **THEN** the system atomically stores the complete set
- **AND** returns the submitted values with all five default indicators set to `false`

#### Scenario: Missing or blank value
- **WHEN** any of the five templates is absent, empty, or whitespace-only
- **THEN** the request fails with `400 Bad Request`
- **AND** the previously stored set remains unchanged

#### Scenario: Invalid template syntax
- **WHEN** any submitted template has invalid FreeMarker syntax
- **THEN** the request fails with `400 Bad Request`
- **AND** the previously stored set remains unchanged

#### Scenario: Runtime variables are unavailable during save validation
- **WHEN** a syntactically valid template references a supported runtime variable that has no value during save
- **THEN** save validation does not reject the template for the missing runtime value
- **AND** runtime value validation remains deferred until the template is rendered for its operation

### Requirement: Publication-template API preserves full-set contracts
The system SHALL expose project publication templates through the existing `GET`, `PUT`, and idempotent `DELETE` operations. All successful operations SHALL return the same response shape containing five values and five default indicators.

#### Scenario: Read effective templates
- **WHEN** an authorized viewer calls `GET /api/projects/{projectId}/publication-templates`
- **THEN** the system returns the effective complete set and its five default indicators

#### Scenario: Save complete templates
- **WHEN** an authorized editor calls `PUT /api/projects/{projectId}/publication-templates` with a valid complete set
- **THEN** the system stores and returns that complete project set

#### Scenario: Reset stored templates
- **WHEN** an authorized editor calls `DELETE /api/projects/{projectId}/publication-templates`
- **THEN** the system removes the complete project set
- **AND** returns the current five packaged defaults with all default indicators set to `true`

#### Scenario: Repeat reset without an override
- **WHEN** an authorized editor calls the delete operation for a project that has no stored set
- **THEN** the operation succeeds idempotently
- **AND** returns the current five packaged defaults with all default indicators set to `true`

### Requirement: Legacy filesystem overrides are isolated
The system SHALL neither read, import, modify, nor delete legacy project publication-template files after database-backed storage is enabled.

#### Scenario: Legacy files exist without a database override
- **WHEN** legacy template files exist for a project that has no stored database set
- **THEN** effective-template reads return the complete set of packaged defaults
- **AND** the legacy files remain unchanged

#### Scenario: A complete set is saved after upgrade
- **WHEN** a project with legacy files saves a valid complete set after upgrade
- **THEN** the system stores the submitted set in the database
- **AND** does not read, overwrite, or delete the legacy files

### Requirement: Settings UI resets all templates explicitly
The project settings UI SHALL offer one action to restore all five templates, enabled only for a stored project set. It SHALL obtain confirmation that names the full scope before sending the reset request.

#### Scenario: Project uses packaged defaults
- **WHEN** all five default indicators are `true`
- **THEN** the restore-all action is disabled

#### Scenario: Project uses a stored override
- **WHEN** all five default indicators are `false`
- **THEN** the restore-all action is enabled unless a template operation is already pending

#### Scenario: Save is blocked while a reset is pending
- **WHEN** a reset request is in flight
- **THEN** the save action is unavailable until that reset completes

#### Scenario: User opens reset confirmation
- **WHEN** the user selects the restore-all action
- **THEN** the confirmation identifies the publication commit message, approval commit message, takeover snapshot commit message, pull-request title, and pull-request body
- **AND** explains that packaged application templates will replace them
- **AND** a generic wording that omits the five-template scope is not acceptable

#### Scenario: User cancels reset
- **WHEN** the user cancels the confirmation
- **THEN** no delete request is sent
- **AND** the current editor values remain unchanged

#### Scenario: Reset succeeds without newer edits
- **WHEN** the confirmed reset succeeds and the editor values have not changed since the request started
- **THEN** all five editors are replaced with values from the response
- **AND** all five default indicators become `true`
- **AND** the UI reports successful restoration

#### Scenario: Reset fails
- **WHEN** the confirmed reset request fails
- **THEN** the editor values and default indicators remain unchanged
- **AND** the UI reports the failure

### Requirement: Reset UI text is localized in both interface languages
All user-visible reset text SHALL be provided through the interface localization mechanism in Russian and English, with equivalent meaning in both languages. The UI SHALL NOT contain hard-coded user-visible strings for this workflow.

#### Scenario: Interface language is Russian
- **WHEN** the interface language is Russian
- **THEN** the restore-all label, confirmation body, unsaved-draft warning, success message, and failure message are rendered in Russian

#### Scenario: Interface language is English
- **WHEN** the interface language is English
- **THEN** the same five texts are rendered in English
- **AND** they state the same five-template scope and consequences as the Russian texts

#### Scenario: A localization entry is missing
- **WHEN** any of those texts lacks an entry in one of the two locales
- **THEN** the change is incomplete, because both locales must define the same keys
