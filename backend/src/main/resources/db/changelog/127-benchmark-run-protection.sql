--liquibase formatted sql
--changeset hgd:127-benchmark-run-protection
ALTER TABLE runs ADD COLUMN benchmark_protected BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE runs SET benchmark_protected = TRUE WHERE launch_source = 'BENCHMARK';
CREATE INDEX idx_runs_benchmark_protected ON runs (benchmark_protected, created_at);

--changeset hgd:127-benchmark-run-delete-guard dbms:postgresql splitStatements:false
CREATE OR REPLACE FUNCTION guard_benchmark_run_delete()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.benchmark_protected AND current_setting('hgsdlc.allow_benchmark_purge', true) IS DISTINCT FROM 'true' THEN
        RAISE EXCEPTION 'Protected benchmark Run % requires explicit operator purge', OLD.id;
    END IF;
    RETURN OLD;
END;
$$;

--changeset hgd:127-benchmark-run-delete-trigger dbms:postgresql
CREATE TRIGGER trg_guard_benchmark_run_delete
BEFORE DELETE ON runs FOR EACH ROW EXECUTE FUNCTION guard_benchmark_run_delete();

--changeset hgd:127-benchmark-source-update-guard dbms:postgresql splitStatements:false
CREATE OR REPLACE FUNCTION guard_benchmark_source_update()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.benchmark_protected AND OLD.launch_source <> 'BENCHMARK' THEN
        RAISE EXCEPTION 'Protected source Run % is immutable', OLD.id;
    END IF;
    IF OLD.benchmark_protected AND NOT NEW.benchmark_protected THEN
        RAISE EXCEPTION 'Benchmark protection cannot be removed from Run %', OLD.id;
    END IF;
    RETURN NEW;
END;
$$;

--changeset hgd:127-benchmark-source-update-trigger dbms:postgresql
CREATE TRIGGER trg_guard_benchmark_source_update
BEFORE UPDATE ON runs FOR EACH ROW EXECUTE FUNCTION guard_benchmark_source_update();
