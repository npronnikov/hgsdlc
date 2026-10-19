# Spec Delta

## ADDED Requirements

### Requirement: Discussion authors use their current profile display names

Review discussion headers SHALL show the author's current profile display name for CODE roots, GENERAL roots and replies. The server SHALL resolve that name from the persisted author user id, independently of the viewer's identity. Successful root creation, reply creation and discussion reads SHALL include a nonblank `author_display_name` alongside the existing `author_user_id`, saved `author_username` and saved `author_role`. When the author is missing or the profile display name is null, empty or whitespace-only, `author_display_name` SHALL fall back to that message's saved username. Disabled authors with a usable profile display name SHALL retain that display name in history. Clients SHALL prefer nonblank `author_display_name` and SHALL fall back to saved `author_username` for older responses without a usable display name. Display names SHALL be rendered as plain text.

#### Scenario: Administrator renames an author before a new message
- **WHEN** an administrator changes the author's display name to "Иван Петров" while the login remains `ivan`, and that author posts a code comment, general comment or reply
- **THEN** the successful response contains `author_display_name: "Иван Петров"` and `author_username: "ivan"`
- **AND** the discussion header shows "Иван Петров"

#### Scenario: Different authors in one discussion
- **WHEN** a reader loads a root and replies written by different users with display names different from their logins
- **THEN** each message shows its own author's current display name, including when authors share the same display name
- **AND** author identity continues to be determined by user id

#### Scenario: Author is deleted or has an unusable display name
- **WHEN** a readable discussion contains a message whose author no longer exists or whose profile display name is blank
- **THEN** the response and header use the message's saved username and the discussion remains readable

#### Scenario: Author is disabled
- **WHEN** an authorized reader opens a message written by a disabled author with a nonblank display name
- **THEN** the header shows that display name without granting the author any new access

#### Scenario: Older backend response has no display name
- **WHEN** the client receives a root or reply without a usable `author_display_name`
- **THEN** the header shows the saved `author_username`

### Requirement: Profile renames refresh existing discussion attribution

Subsequent successful discussion reads SHALL resolve current display names for existing roots and replies, including messages created before this capability, closed gates and completed runs without a workspace. The client SHALL use refreshed server attribution for message ids included in a successful reload or active-gate polling response, even when those messages were acknowledged locally before the rename. It SHALL retain locally accepted messages and replies absent from that response and SHALL preserve drafts and deterministic message ordering. A rename SHALL NOT alter stored message identity, role snapshots, content, selection context, timestamps or request keys. Refreshing closed-gate history SHALL require only reopening or explicitly reloading it; continuous polling of closed gates SHALL NOT be required.

#### Scenario: Existing comments reflect a later rename
- **WHEN** an administrator changes an author's display name after roots and replies were saved and a participant successfully reloads the discussion
- **THEN** all returned messages by that author show the new display name with the original ids, bodies and timestamps

#### Scenario: Polling replaces locally acknowledged names
- **WHEN** a participant saves a root and reply, the author is renamed, and active-gate polling returns those ids with updated names
- **THEN** updated names replace locally cached attribution for both the root and reply
- **AND** messages are not duplicated, accepted messages absent from the response are retained, and drafts remain intact

#### Scenario: Closed history has no workspace
- **WHEN** an authorized participant reopens a closed gate after an author rename and workspace cleanup
- **THEN** its saved discussion is readable with current author display names and historical code context

### Requirement: Display name projection preserves discussion replay identity

An exact successful root or reply replay SHALL return the same saved message id and immutable message data without creating a duplicate, subject to existing access checks. Its `author_display_name` SHALL be resolved from the current profile when forming the response and SHALL be allowed to differ from the earlier acknowledgment after a profile rename. Display names SHALL be server-derived response metadata, SHALL NOT participate in the request fingerprint, and SHALL NOT change message permissions, reviewer slot ownership, gate state or stored receipts.

#### Scenario: Rename between acceptance and exact replay
- **WHEN** a root or reply is accepted, the author's display name changes, and the identical request is replayed with the original request key
- **THEN** the original message is returned once with the current display name
- **AND** persisted message data and the saved request receipt remain unchanged

#### Scenario: Access is revoked before replay
- **WHEN** the author loses run access and retries a previously accepted request after a rename
- **THEN** the existing access policy rejects the replay rather than exposing a message through display-name resolution

### Requirement: Role review status headers use current participant names

The manual gate role status header SHALL show the current profile display name for the initial decision author and each claimed reviewer, including visible tags, accessible status labels and tooltips. Review reads and successful start/decision responses SHALL include cycle.initiated_by_display_name and slots[].reviewer_display_name, resolved by saved user id with saved username fallback for missing or blank profiles. Unclaimed roles SHALL remain without an actor name. Renames SHALL appear after existing polling or reopening closed history. Persisted cycle/slot attribution, versions, decisions and command receipts SHALL remain unchanged; exact replay SHALL project current names after existing access checks. Older responses SHALL fall back to saved usernames.

#### Scenario: Role participants are renamed
- **WHEN** an administrator renames the initial decision author and a reviewer after their decisions
- **THEN** the next review read and exact command replay expose their current display names
- **AND** the header and tooltips use those names with unchanged roles and statuses
- **AND** saved decisions, usernames, ids and receipt payloads remain unchanged

#### Scenario: Role is unclaimed or has no usable profile name
- **WHEN** a role is unclaimed or its saved actor has a missing/blank profile name
- **THEN** an unclaimed role shows no actor and a claimed role falls back to its saved username
