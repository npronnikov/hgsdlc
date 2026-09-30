---
key: capabilities/observability/platform-state
title: Server status and working file cleanup
group: Observability
order: 28
status: implemented
last_updated: 2026-09-25
id: OBS-002
domain: observability
---

# Server status and working file cleanup

Monitor server load and free disk space to spot resource shortages in time. This is also where you configure cleanup of Run working directories that no longer need to be retained.

## Who can use it

`ADMIN` and `FLOW_CONFIGURATOR`.

## How it works

1. Open the Server status section in settings.
2. Check CPU load, memory, and the state of the agent's ACP processes.
3. Configure metric intervals, working directory retention periods, the cleanup schedule, and the minimum free space reserve.
4. Check the rules for completed and active Runs separately. When space is low, cleanup starts with the oldest directories that match these rules.
5. Review the cleanup log. If needed, run cleanup manually after saving any results you need.

## Retained data

Cleanup deletes Run working files. Run records, audit data, and `.hgsdlc` service data are retained; deleted code and artifacts from the Workspace are no longer available.

## Things to consider

- The retention period for completed Runs does not itself apply to active working directories: separate rules apply to them.
- A deletion error is recorded and does not mark a Run as successfully completed.
- Cleanup affects only working directories managed by the platform.

## Where to find it

- In the application: `/settings`, Server status section.

## Further reading

- [Run Console and audit](run-observability.md)
- [Workspace, code, and artifacts](../artifacts/workspace-code-artifacts.md)
- The server status capability is described in the [2.1 release notes](../../../../releases/release-notes-2.1.0.md).
