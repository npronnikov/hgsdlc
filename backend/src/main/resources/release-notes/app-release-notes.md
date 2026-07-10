## Version 1.1.0

- The Rules catalog section has been removed. Project rules are now managed from project settings, so teams can configure repository-specific instructions in the same place where other project-level behavior is controlled. Existing rule templates are no longer presented as a separate catalog area.
- Added a Subagents section to the catalog. It provides a dedicated place to browse and manage reusable subagent definitions separately from skills and flows, making it easier to keep specialized reviewer, auditor, and helper agents available for project workflows.

## Version 1.0.0

- Added a new role model. Platform roles, such as `ADMIN` and `FLOW_CONFIGURATOR`, grant cross-project capabilities for operating the catalog, users, and system settings. Team roles, such as `PRODUCT_OWNER` and `TEAM_MEMBER`, are scoped to delivery work: they determine who can launch product flows, answer assigned gates, and participate in team-specific workflows.
- Added the code editor and redesigned human takeover. A human can now take over a gate, edit files directly in the run workspace through the browser editor, review the resulting diff, and return control to the runtime without a separate local checkout. Remote takeover is still supported for cases where changes are made in an external repository branch.
- Added editable commit message templates. Project settings now allow teams to customize publication and human approval commit messages, while the runtime renders those templates from run, environment, step, and gate context.
- Fixed pull request handling in Source Control integrations. Pull request creation and publication now work correctly for both GitHub and Bitbucket-backed projects.
