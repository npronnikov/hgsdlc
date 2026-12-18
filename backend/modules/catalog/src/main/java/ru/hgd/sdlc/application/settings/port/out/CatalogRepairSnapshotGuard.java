package ru.hgd.sdlc.application.settings.port.out;

/** Orchestration backfills missing launch snapshots before a catalog full repair in the same transaction. */
public interface CatalogRepairSnapshotGuard {
    void backfillMissing();
}
