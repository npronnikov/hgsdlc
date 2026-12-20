package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.execution.port.in.RunPurgeUseCase;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=standalone", "hgsdlc.scheduler.enabled=false"
})
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class RunRetentionPurgeH2Test {
    @Autowired JdbcTemplate jdbc;
    @Autowired RunPurgeUseCase purge;
    @TempDir Path root;

    @Test
    void cutoffAndKeysetPaginationUseLatestActivityInH2() {
        UUID projectId = UUID.randomUUID();
        UUID teamId = UUID.randomUUID();
        UUID providerId = UUID.randomUUID();
        jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,?,'ACTIVE',now(),now())",
                teamId, "Retention team");
        jdbc.update("INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at) VALUES (?,?,'GITHUB',now(),now())",
                providerId, "Retention SCM");
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,?,'ACTIVE',?,?,now(),now())
                """, projectId, "Retention project", teamId, providerId);
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key)
                VALUES ('retention-owner',?,'http://worker.invalid','UNREACHABLE',now(),0,?,'local')
                """, UUID.randomUUID(), root.toString());
        for (int i = 0; i < 101; i++) insertRun(projectId);
        UUID recent = insertRun(projectId);
        jdbc.update("UPDATE runs SET finished_at=now() WHERE id=?", recent);
        UUID invocationId = UUID.randomUUID();
        Instant cutoff = Instant.parse("2026-02-01T00:00:00Z");

        assertThat(purge.purgeExpired(cutoff, invocationId, Supplier::get))
                .isEqualTo(new RunPurgeUseCase.AgePurgeResult(101, 0, 0, false));
        assertThat(jdbc.queryForList("SELECT id FROM runs", UUID.class)).containsExactly(recent);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM workspace_cleanup_jobs", Integer.class)).isEqualTo(101);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM run_purge_audit WHERE scheduler_invocation_id=?",
                Integer.class, invocationId)).isEqualTo(2);
    }

    private UUID insertRun(UUID projectId) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,
                    workspace_root,worker_id)
                VALUES (?,?,'main','test@1','{}','COMPLETED','done','test','actor',
                    '2026-01-01T00:00:00Z',?,'REQUIRE_ALL_GATES','RUN_CONSOLE',?,'retention-owner')
                """, id, projectId, "retention-" + id, root.resolve("runs").resolve(id.toString()).toString());
        return id;
    }
}
