# Analytics UI verification

These screenshots show the real frontend with explicit browser-test API fixtures, not production statistics.

- `analytics-team-results.png`: team and participant results visible to a member of another team.
- `analytics-member-results.png`: participant drawer with run statuses and failure code.
- `analytics-mobile.png`: shared filters and summaries on a 390px viewport.

Generate against a local Vite server using `node e2e/scripts/check-analytics-ui.mjs`.
Set `ANALYTICS_UI_URL` when the frontend uses a port other than 15173.
The script checks all-role analytics visibility, participant details, direct Analytics autonomy links, preserved filters, role-specific tabs, browser errors and viewport overflow.

- `projects-without-autonomy-link.png`: project cards after removing dashboard navigation. The browser smoke clicks the card title and verifies that the Projects route remains selected.
