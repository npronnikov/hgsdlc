package ru.hgd.sdlc.runtime;

import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ExternalRunActorMigrationH2Test extends ExternalRunActorMigrationContract {
    @Override
    DriverManagerDataSource database() {
        return new DriverManagerDataSource("jdbc:h2:mem:actor-run-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    }
}

abstract class ExternalRunActorMigrationContract extends ExternalMigrationFixture {
    @Test
    void preservesLegacyAuthorsAndKeyIdsIndependentOfKeyLifecycle() throws Exception {
        var ds = database();
        var jdbc = new JdbcTemplate(ds);
        before("169-run-api-key.sql");
        try (var resources = new CompositeResourceAccessor(new DirectoryResourceAccessor(temp), new ClassLoaderResourceAccessor())) {
            migrate(ds, "prior.yaml", resources);
            jdbc.update("""
                    INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,
                        capacity,workspace_root,execution_profile_key,schedule_leader)
                    VALUES ('fixture-worker',?,'http://worker.invalid','READY',now(),3,'/fixture','example',FALSE)
                    """, UUID.randomUUID());
            UUID old = insert(jdbc, "legacy");
            migrate(ds, MASTER, resources);
            assertThat(jdbc.queryForObject("SELECT created_by FROM runs WHERE id=?", String.class, old)).isEqualTo("legacy");
            assertThat(jdbc.queryForObject("SELECT api_key_id FROM runs WHERE id=?", UUID.class, old)).isNull();
            UUID system = UUID.randomUUID();
            UUID user = UUID.randomUUID();
            for (UUID id : java.util.List.of(system, user)) {
                boolean human = id.equals(user);
                jdbc.update("""
                        INSERT INTO api_keys(id,name,key_prefix,key_hash,expires_at,created_at,created_by,key_type,actor_user_id)
                        VALUES (?, 'same-name', ?, 'fixture', '2099-01-01', now(), 'issuer', ?, ?)
                        """, id, human ? "user" : "system", human ? "USER" : "SYSTEM", human ? UUID.randomUUID() : null);
                UUID run = insert(jdbc, human ? "original-login" : "system");
                jdbc.update("UPDATE runs SET api_key_id=? WHERE id=?", id, run);
                jdbc.update("UPDATE api_keys SET revoked_at=now() WHERE id=?", id);
                jdbc.update("DELETE FROM api_keys WHERE id=?", id);
                assertThat(jdbc.queryForObject("SELECT api_key_id FROM runs WHERE id=?", UUID.class, run)).isEqualTo(id);
                assertThat(jdbc.queryForObject("SELECT created_by FROM runs WHERE id=?", String.class, run))
                        .isEqualTo(human ? "original-login" : "system");
            }
            UUID ui = insert(jdbc, "ui");
            assertThat(jdbc.queryForObject("SELECT api_key_id FROM runs WHERE id=?", UUID.class, ui)).isNull();
        }
    }

    private UUID insert(JdbcTemplate jdbc, String creator) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,worker_id)
                VALUES (?,?,'main','fixture@1','{}','COMPLETED','build','fixture',?,CURRENT_TIMESTAMP,'work',
                    'REQUIRE_ALL_GATES','RUN_CONSOLE','fixture-worker')
                """, id, UUID.randomUUID(), creator);
        return id;
    }
}
