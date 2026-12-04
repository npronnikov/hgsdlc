## ADDED Requirements

### Requirement: Publish repositories with effective changes

For PR, BRANCH and DIRECT_PUSH Runs the system SHALL determine publication eligibility separately for each repository after final local commits, using the tree difference from the common ancestor with the target branch to the current work branch head.

#### Scenario: All repositories have an empty result
- **WHEN** a successful Run has no effective changes in any selected repository and no outstanding PR
- **THEN** the Run completes with publish status SUCCEEDED, skips push and PR stages for every repository, and never enters AWAITING_MERGE

#### Scenario: Changes were committed before finalization
- **WHEN** the working tree is clean and earlier work branch commits contain effective changes
- **THEN** the repository is published according to the selected mode

#### Scenario: Work branch changes cancel out
- **WHEN** a change and its revert leave the work branch tree identical to the common ancestor
- **THEN** the publisher performs no push and opens no PR for that repository

#### Scenario: Only some repositories changed
- **WHEN** a PR Run has both changed and unchanged repositories
- **THEN** only changed repositories are pushed and receive PRs, and only their PRs participate in merge tracking
- **AND** once all those PRs merge the Run completes

#### Scenario: Comparison cannot be completed
- **WHEN** Git cannot establish the comparison base or fails to compare the trees
- **THEN** publication reports a diagnostic failure distinguishable from a successful empty result

#### Scenario: Retry after partial publication
- **WHEN** publication resumes after a failure and the work branch head or target may have moved
- **THEN** eligibility is evaluated again and existing PRs are reconciled without duplicates
- **AND** the Run cannot complete while a previously published PR still awaits merge
