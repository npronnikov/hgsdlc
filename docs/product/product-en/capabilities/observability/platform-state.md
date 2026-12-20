---
key: capabilities/observability/platform-state
title: Server status and Run deletion
group: Observability
order: 28
status: implemented
last_updated: 2026-12-20
id: OBS-002
domain: observability
---

# Server status and Run deletion

Monitor server load and free disk space to spot resource shortages in time. Data Maintenance configures complete deletion of Runs by retention period.

## Who can use it

`ADMIN` and `FLOW_CONFIGURATOR`.

## How it works

1. Open Settings → Workers and select a worker in the table to inspect CPU, memory, disk space, and logs.
2. Open Data Maintenance to set the retention period for completed Runs (120 days by default) and the cleanup cron. Retention starts at the last activity of each Run.
3. Use Delete Runs by Date for manual deletion, including emergency disk space recovery. Choose a date no later than yesterday, review the preview, and confirm. Operators can explicitly include protected benchmark Runs.
4. Check the global `run-retention-purge` job history for database deletion results. The cleanup queue shows pending jobs and errors by owner. A Worker processes its own queue upon startup and every 120 seconds. Previous file cleanup logs remain available separately.

## Retained data

Automatic and manual purge irreversibly remove eligible Run records, audit data, related database records, and entire Run directories, including logs, artifacts and `.hgsdlc`. Automatic purge preserves active and protected Runs.

## Things to consider

- Run retention affects team analytics and project autonomy reports. Reports for 7, 30, or 90 days require retained history for that period; comparisons with the previous period require history for both periods. Purged Runs disappear from reports. Changing retention to less than 90 days requires confirmation.
- Low disk space does not trigger deletion. Operators can delete old Runs by date to recover space.
- Each directory is removed by its owning Worker. Pending jobs persist while a Worker is unavailable.

## Where to find it

- In the application, open `/settings` and choose Data Maintenance or Workers.

## Further reading

- [Run Console and audit](run-observability.md)
- [Workspace, code, and artifacts](../artifacts/workspace-code-artifacts.md)
- The server status capability is described in the [2.1 release notes](../../../../releases/release-notes-2.1.0.md).
