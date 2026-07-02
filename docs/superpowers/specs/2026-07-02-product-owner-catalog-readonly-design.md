# Product Owner Catalog Read-Only Design

**Problem**

`PRODUCT_OWNER` sees the `Rules` and `Skills` catalog sections, but cannot open individual entries because the frontend redirects detail routes back to `/overview`. This creates a broken UX: the catalogs are visible, but their content is inaccessible.

**Goal**

Allow `PRODUCT_OWNER` to open rule and skill entries in read-only mode, while preserving edit, create, delete, and publication actions for `ADMIN` and `FLOW_CONFIGURATOR` only.

**Design**

1. `Rules` and `Skills` remain visible in navigation for `PRODUCT_OWNER`.
2. `PRODUCT_OWNER` can open `/rules/:ruleId` and `/skills/:skillId`.
3. Rule and skill detail pages render in read-only mode for `PRODUCT_OWNER`.
4. Create routes and all write actions remain restricted to `ADMIN` and `FLOW_CONFIGURATOR`.
5. Existing platform-operator editing flows remain unchanged.

**Non-Goals**

- Do not grant `PRODUCT_OWNER` any catalog mutation capability.
- Do not change backend write authorization for rules or skills.
- Do not change visibility of `Catalog Requests`, which remains a platform-operator surface.

**Assumptions**

- Backend read endpoints for rules and skills are already available to authenticated users.
- `RuleEditor` and `SkillEditor` already support a non-editing state by hiding actions and disabling fields when catalog-management rights are absent.

**Frontend Changes**

- Relax route guards for `/rules/:ruleId` and `/skills/:skillId` so authenticated `PRODUCT_OWNER` users can enter the detail pages.
- Keep `/rules/create`, `/skills/create`, and all editor write controls restricted to platform operators.
- Preserve list-page behavior where `New Rule` and `New Skill` buttons are shown only to users who can manage the catalog.

**Verification**

- `PRODUCT_OWNER` can open a rule card from `/rules` and stay on the rule detail page.
- `PRODUCT_OWNER` can open a skill card from `/skills` and stay on the skill detail page.
- `PRODUCT_OWNER` does not see edit, save, publish, delete, or create controls.
- `ADMIN` and `FLOW_CONFIGURATOR` retain existing edit behavior.
