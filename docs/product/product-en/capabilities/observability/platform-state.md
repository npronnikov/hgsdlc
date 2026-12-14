---
key: capabilities/observability/platform-state
title: Server status and working file cleanup
group: Observability
order: 28
status: implemented
last_updated: 2026-10-31
id: OBS-002
domain: observability
---

# Server status and working file cleanup

Monitor server load and free disk space to spot resource shortages in time. This is also where you configure cleanup of Run working directories that no longer need to be retained.

## Who can use it

`ADMIN` and `FLOW_CONFIGURATOR`.

## How it works

1. Open Settings → Workers and select a worker in the table.
2. Check CPU load, memory, disk space, and the ACP pool in the panel below the table.
3. Open Server Settings to configure metric intervals, working directory retention periods, the cleanup schedule, and the minimum free space reserve.
4. Check the rules for completed and active Runs separately. When space is low, cleanup starts with the oldest directories that match these rules.
5. Review automatic working file cleanup in the cleanup log. To permanently delete old Runs, click **Clean up now** and choose a date no later than yesterday. Eligible Runs created through that date are deleted with their related database records and entire directories, including `.hgsdlc`. The application then shows the number of deleted Runs.

## Retained data

Automatic cleanup deletes Run working files. Run records, audit data, and `.hgsdlc` contents are retained; deleted code from the Workspace is no longer available. Manual purge by date deletes Run records and entire Run directories.

## Things to consider

- The retention period for completed Runs does not itself apply to active working directories: separate rules apply to them.
- A deletion error is recorded and does not mark a Run as successfully completed.
- Cleanup affects only working directories managed by the platform.

## Where to find it

- In the application, open `/settings` and choose Server Settings or Workers.

## Further reading

- [Run Console and audit](run-observability.md)
- [Workspace, code, and artifacts](../artifacts/workspace-code-artifacts.md)
- The server status capability is described in the [2.1 release notes](../../../../releases/release-notes-2.1.0.md).
