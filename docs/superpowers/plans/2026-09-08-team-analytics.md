# Team analytics implementation

## Delivered scope

- Global Analytics entry before Projects; all four user roles see Team results and Autonomy and all teams/participants.
- Real production outcomes with equal previous-period comparison, participant details, known-token coverage and separate SCHEDULE/EXTERNAL_API automation rows.
- MANAGER and its experimental migrations removed. Generic project/run permissions preserved. Project cards do not open autonomy; old autonomy UI routes and their compatibility code are removed.
- Autonomy assistant context retains project-specific conversations and period, without exposing project configuration.

## Final architecture

- All dashboard endpoints belong to AnalyticsController, including `/api/analytics/projects/{projectId}/autonomy`. The old project API route is removed.
- Reuse the existing ProjectAutonomyQueryUseCase and calculation service; team statistics implement TeamAnalyticsQueryUseCase. Controllers depend on these input ports.
- AnalyticsRestMapper and response DTOs own HTTP mapping; application results have no Jackson naming annotations. Project REST controller/mapper no longer own autonomy.
- SecurityConfig accepts all four user roles on `/api/analytics/**` and excludes API keys. No analytics-specific AuthorizationService methods.
- Frontend autonomy components, model, formatting and API live under analytics/autonomy. Remove the obsolete standalone project page and loader; reuse the existing cards/table through Analytics.
- Preserve the user's separate Lombok constructor refactoring and staged work.

## Verification

See `docs/superpowers/reviews/2026-09-08-team-analytics.md` for current checks and adversarial review. Contract tests target the new route and cover all user roles, anonymous/API-key rejection and unchanged calculation results. Architecture tests enforce adapter and result boundaries. Browser tests check the new API request, direct Analytics navigation, project-card behavior and mobile layout.

## Data definitions

See `docs/superpowers/specs/2026-09-08-team-analytics-design.md`. Team ownership and roster are current; no historical ownership snapshot or ROI is fabricated. Browser screenshots use explicit test fixtures. No deployment or external data modification was performed.
