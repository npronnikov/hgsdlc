package ru.hgd.sdlc.adapters.persistence.assistant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.worker.enabled=true", "hgsdlc.worker.schema-v2.enabled=true",
        "hgsdlc.worker.execution-profile-key=gate-chat-test"
})
class GateChatBindingPostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        for (String target : List.of("worker-v2-cutover", "worker-v2-schema")) {
            HgdSdlcApplication.main(new String[] {
                    "--hgsdlc.schema-migrate-only=true", "--hgsdlc.schema-target=" + target,
                    "--spring.datasource.url=" + DATABASE.getJdbcUrl(),
                    "--spring.datasource.username=" + DATABASE.getUsername(),
                    "--spring.datasource.password=" + DATABASE.getPassword()
            });
        }
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired GateChatStore store;

    @Test
    void gateConversationChecksCurrentOwnerAndAccessBeforePersistingItsImmutableBinding() {
        var owner = new Identity("gate-worker", UUID.randomUUID());
        var otherWorker = new Identity("other-worker", UUID.randomUUID());
        insertWorker(owner);
        insertWorker(otherWorker);
        UUID runId = UUID.randomUUID();
        UUID gateId = insertRunAndGate(runId, owner.workerId());
        UUID userId = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,username,display_name,created_at) VALUES (?,?,?,now())",
                userId, "gate-chat-" + userId, "Gate chat user");
        var gate = GateInstanceEntity.builder().id(gateId).runId(runId).nodeId("review").build();
        var run = RunEntity.builder().id(runId).flowSnapshotJson("{}").build();

        var expiredOwner = new Identity(owner.workerId(), UUID.randomUUID());
        assertThatThrownBy(() -> store.resolveOwnedConversation(expiredOwner, run, gate, userId, () -> {}))
                .isInstanceOf(RunWorkerUnavailableException.class);
        assertThatThrownBy(() -> store.resolveOwnedConversation(otherWorker, run, gate, userId, () -> {}))
                .isInstanceOf(RunWorkerUnavailableException.class);
        assertThatThrownBy(() -> store.resolveOwnedConversation(owner, run, gate, userId,
                () -> { throw new ForbiddenException("The assignee changed"); })).isInstanceOf(ForbiddenException.class);
        assertThat(jdbc.queryForList("SELECT conversation_id FROM gate_conversation_link WHERE gate_id=?",
                UUID.class, gateId)).isEmpty();

        UUID conversationId = store.resolveOwnedConversation(owner, run, gate, userId, () -> {});

        assertThat(jdbc.queryForMap("SELECT worker_id,bound_run_id FROM assistant_conversations WHERE id=?",
                conversationId)).containsEntry("worker_id", owner.workerId()).containsEntry("bound_run_id", runId);
        assertThat(store.resolveOwnedConversation(owner, run, gate, userId, () -> {})).isEqualTo(conversationId);
        UUID differentRun = UUID.randomUUID();
        jdbc.update("UPDATE assistant_conversations SET bound_run_id=? WHERE id=?", differentRun, conversationId);
        assertThatThrownBy(() -> store.resolveOwnedConversation(owner, run, gate, userId, () -> {}))
                .isInstanceOf(ConflictException.class);
        assertThat(jdbc.queryForObject("SELECT bound_run_id FROM assistant_conversations WHERE id=?",
                UUID.class, conversationId)).isEqualTo(differentRun);
    }

    private void insertWorker(Identity identity) {
        jdbc.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key)
                VALUES (?,?,'http://worker.invalid','READY',now(),1,'/disposable/gate','gate-chat-test')
                """, identity.workerId(), identity.incarnationId());
    }

    private UUID insertRunAndGate(UUID runId, String workerId) {
        var teamId = UUID.randomUUID();
        var providerId = UUID.randomUUID();
        var projectId = UUID.randomUUID();
        var executionId = UUID.randomUUID();
        var gateId = UUID.randomUUID();
        jdbc.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,'Gate team','ACTIVE',now(),now())",
                teamId);
        jdbc.update("""
                INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at)
                VALUES (?,'Gate SCM','GITHUB',now(),now())
                """, providerId);
        jdbc.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,'Gate project','ACTIVE',?,?,now(),now())
                """, projectId, teamId, providerId);
        jdbc.update("""
                INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                    current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,worker_id)
                VALUES (?,?,'main','test@1','{}','WAITING_GATE','review','test','actor',now(),'gate-work',
                    'REQUIRE_ALL_GATES','RUN_CONSOLE',?)
                """, runId, projectId, workerId);
        jdbc.update("""
                INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at)
                VALUES (?,?,'review','human_input',1,'WAITING_GATE',now())
                """, executionId, runId);
        jdbc.update("""
                INSERT INTO gate_instances(id,run_id,node_execution_id,node_id,gate_kind,status,opened_at)
                VALUES (?,?,?,'review','HUMAN_INPUT','AWAITING_INPUT',now())
                """, gateId, runId, executionId);
        return gateId;
    }
}
