---
key: operations
title: Operating an installation
group: Installation and operations
order: 33
status: active
last_updated: 2026-09-25
---

# Operating an installation

Once the installation is ready, configure backups and working file retention. This gives your team a clear way to preserve data and resume work after a failure.

## What to preserve

Use PostgreSQL for ongoing operation. A database backup preserves projects, settings, and history; the Flow catalog in Git and Run working files need to be handled separately. Keep configuration and secrets in secure storage.

Deployments from `deploy` include a PostgreSQL backup script:

```bash
cd deploy
./backup-postgres.sh ./.env.prod
```

This command is for a prepared server configuration with `.env.prod`. It does not apply to the local tutorial setup. Setup, verification, and recovery procedures are described in the [backup guide](../../user-guide/operations/backup-and-restore.md). Test restoration in a separate database.

## Updating

Record the current version and make a backup before changing a server installation. Check compatibility between the database schema and the selected build; restoring an older image does not, by itself, undo migrations. Follow the [upgrade and rollback guide](../../user-guide/operations/upgrading.md).

For CLI installations, `hgsdlc update` updates the CLI, while the application JAR is selected when running `hgsdlc run`. See the [CLI description](capabilities/operations/cli.md) for details.

## Disk usage and diagnostics

Use the server status section to monitor resources and workspace retention. Cleanup frees disk space, but deleted files can no longer be viewed or published from that Run. Before cleanup, make sure any results you need are saved in Git or elsewhere.

If an error occurs, open Run Console first: identify the problematic node and read its log and publication status. Retrying a node, recovering a Run, and retrying publication address different problems and are available depending on the run's state. The [action descriptions](capabilities/execution/run-lifecycle.md) help you choose the right one.
