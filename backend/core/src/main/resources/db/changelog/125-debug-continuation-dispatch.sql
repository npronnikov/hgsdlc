-- liquibase formatted sql

-- changeset runtime:125-debug-continuation-dispatch
ALTER TABLE debug_continuations ADD COLUMN dispatch_epoch BIGINT;
ALTER TABLE debug_continuations DROP CONSTRAINT ck_debug_continuations_status;
ALTER TABLE debug_continuations ADD CONSTRAINT ck_debug_continuations_status
    CHECK (status IN ('PREPARED', 'RESTORING', 'NEEDS_RESTORE', 'NEEDS_DISPATCH', 'COMMITTED'));
