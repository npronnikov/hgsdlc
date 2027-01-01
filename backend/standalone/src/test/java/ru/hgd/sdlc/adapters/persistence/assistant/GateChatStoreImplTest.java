package ru.hgd.sdlc.adapters.persistence.assistant;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAgentSessions;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.GateChatInfoView;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = "hgsdlc.application.role=standalone")
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class GateChatStoreImplTest {

    @Autowired
    private GateChatStore gateChatStore;

    @Autowired
    private AssistantAgentSessions sessions;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactions;

    private UUID ownerUserId;
    private Identity owner;
    private UUID projectId;
    private final Map<UUID, UUID> runsByGate = new java.util.HashMap<>();

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("DELETE FROM workspace_cleanup_jobs");
        jdbcTemplate.execute("DELETE FROM gate_conversation_link");
        runsByGate.clear();
        owner = new Identity("gate-chat-" + UUID.randomUUID(), UUID.randomUUID());
        jdbcTemplate.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key)
                VALUES (?,?,'http://worker.invalid','READY',now(),1,'/disposable/gate','gate-chat-test')
                """, owner.workerId(), owner.incarnationId());
        var teamId = UUID.randomUUID();
        var providerId = UUID.randomUUID();
        projectId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO teams(id,name,status,created_at,updated_at) VALUES (?,?,'ACTIVE',now(),now())",
                teamId, "Gate team " + teamId);
        jdbcTemplate.update("""
                INSERT INTO scm_providers(id,name,scm_provider,created_at,updated_at)
                VALUES (?,?,'GITHUB',now(),now())
                """, providerId, "Gate SCM " + providerId);
        jdbcTemplate.update("""
                INSERT INTO projects(id,name,status,team_id,scm_provider_id,created_at,updated_at)
                VALUES (?,?,'ACTIVE',?,?,now(),now())
                """, projectId, "Gate project " + projectId, teamId, providerId);
        jdbcTemplate.execute("DELETE FROM assistant_chat_messages");
        jdbcTemplate.execute("DELETE FROM assistant_proposals");
        jdbcTemplate.execute("DELETE FROM assistant_conversations");
        ownerUserId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, username, display_name, role, password_hash, enabled, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                ownerUserId,
                "gate-chat-owner-" + ownerUserId,
                "Gate chat owner",
                "FLOW_CONFIGURATOR",
                "noreply",
                true,
                Timestamp.from(Instant.now())
        );
    }

    @Test
    void firstAskCreatesConversationAndGateLink() {
        UUID gateId = UUID.randomUUID();

        UUID conversationId = resolveOwnedConversation(gateId, null, "review");

        Assertions.assertNotNull(conversationId);
        Integer linkCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gate_conversation_link WHERE gate_id = ?",
                Integer.class, gateId);
        Assertions.assertEquals(1, linkCount);
        Integer conversationCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM assistant_conversations WHERE id = ?",
                Integer.class, conversationId);
        Assertions.assertEquals(1, conversationCount);
        Assertions.assertEquals(owner.workerId(), jdbcTemplate.queryForObject(
                "SELECT worker_id FROM assistant_conversations WHERE id=?", String.class, conversationId));
        Assertions.assertEquals(runsByGate.get(gateId), jdbcTemplate.queryForObject(
                "SELECT bound_run_id FROM assistant_conversations WHERE id=?", UUID.class, conversationId));
    }

    @Test
    void conversationTitleComesFromFlowSnapshotNodeTitle() {
        UUID gateId = UUID.randomUUID();
        String snapshot = """
                {"nodes":[{"id":"draft","title":"Draft implementation"},{"id":"review","title":"  Review the change  "}]}
                """;

        UUID conversationId = resolveOwnedConversation(gateId, snapshot, "review");

        Assertions.assertEquals("Review the change", titleOf(conversationId));
    }

    @Test
    void conversationTitleFallsBackToNodeIdOnBrokenOrEmptySnapshot() {
        Assertions.assertEquals(
                "review",
                titleOf(resolveOwnedConversation(
                        UUID.randomUUID(), "not-json{", "review")));
        Assertions.assertEquals(
                "review",
                titleOf(resolveOwnedConversation(
                        UUID.randomUUID(), null, "review")));
        Assertions.assertEquals(
                "review",
                titleOf(resolveOwnedConversation(
                        UUID.randomUUID(), "{}", "review")));
        Assertions.assertEquals(
                "review",
                titleOf(resolveOwnedConversation(
                        UUID.randomUUID(),
                        "{\"nodes\":[{\"id\":\"draft\",\"title\":\"Draft\"}]}", "review")));
    }

    @Test
    void conversationTitleIsTruncatedTo120Chars() {
        String longTitle = "t".repeat(200);

        UUID conversationId = resolveOwnedConversation(
                UUID.randomUUID(),
                "{\"nodes\":[{\"id\":\"review\",\"title\":\"" + longTitle + "\"}]}", "review");

        Assertions.assertEquals(120, titleOf(conversationId).length());
    }

    @Test
    void conversationTitleTruncationDoesNotSplitSurrogatePairs() {
        String emoji = "🚀";
        String longTitle = "x" + emoji.repeat(60);

        UUID conversationId = resolveOwnedConversation(
                UUID.randomUUID(),
                "{\"nodes\":[{\"id\":\"review\",\"title\":\"" + longTitle + "\"}]}", "review");

        String stored = titleOf(conversationId);
        Assertions.assertTrue(stored.length() <= 120);
        Assertions.assertEquals("x" + emoji.repeat(59), stored);
    }

    @Test
    void existingConversationTitleIsNotOverwrittenOnReuse() {
        UUID gateId = UUID.randomUUID();
        UUID conversationId = resolveOwnedConversation(
                gateId, "{\"nodes\":[{\"id\":\"review\",\"title\":\"Renamed by user\"}]}", "review");

        UUID reused = resolveOwnedConversation(
                gateId, "{\"nodes\":[{\"id\":\"review\",\"title\":\"Other\"}]}", "review");

        Assertions.assertEquals(conversationId, reused);
        Assertions.assertEquals("Renamed by user", titleOf(conversationId));
    }

    @Test
    void secondAskForSameGateReusesConversation() {
        UUID gateId = UUID.randomUUID();

        UUID first = resolveOwnedConversation(gateId, null, "review");
        UUID second = resolveOwnedConversation(gateId, null, "review");

        Assertions.assertEquals(first, second);
        Integer linkCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gate_conversation_link WHERE gate_id = ?",
                Integer.class, gateId);
        Assertions.assertEquals(1, linkCount);
        Integer conversationCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM assistant_conversations",
                Integer.class);
        Assertions.assertEquals(1, conversationCount);
    }

    @Test
    void findMessagesByGateIdReturnsHistoryOldestFirst() {
        UUID gateId = UUID.randomUUID();
        UUID conversationId = resolveOwnedConversation(gateId, null, "review");
        // Deterministic timestamps so oldest-first ordering is asserted, not
        // Instant.now()-resolution dependent.
        Instant older = Instant.parse("2026-08-11T08:00:00Z");
        Instant newer = Instant.parse("2026-08-11T08:05:00Z");
        jdbcTemplate.update(
                "INSERT INTO assistant_chat_messages (id, conversation_id, role, content, created_at) "
                        + "VALUES (?, ?, 'user', 'first', ?)",
                UUID.randomUUID(), conversationId, Timestamp.from(older));
        jdbcTemplate.update(
                "INSERT INTO assistant_chat_messages (id, conversation_id, role, content, created_at) "
                        + "VALUES (?, ?, 'agent', 'second', ?)",
                UUID.randomUUID(), conversationId, Timestamp.from(newer));

        List<GateChatMessageView> history = gateChatStore.history(gateId, ownerUserId).messages();

        Assertions.assertEquals(2, history.size());
        Assertions.assertEquals("first", history.get(0).content());
        Assertions.assertEquals("second", history.get(1).content());
    }

    @Test
    void gateHistoryReplayAndResetAreIsolatedForTwoOwners() {
        UUID gateId = UUID.randomUUID();
        UUID firstOwner = ownerUserId;
        UUID first = resolveOwnedConversation(gateId, null, "review");
        gateChatStore.acceptQuestion(first, firstOwner, "private question", "first");
        gateChatStore.recordAnswer(first, "private answer", "first", false);
        Assertions.assertEquals("private answer", gateChatStore.acceptQuestion(
                first, firstOwner, "private question", "first").orElseThrow());

        ownerUserId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, username, display_name, created_at) VALUES (?, ?, 'Reviewer', now())",
                ownerUserId, "gate-chat-owner-" + ownerUserId);
        Assertions.assertNull(gateChatStore.history(gateId, ownerUserId).conversationId());
        Assertions.assertTrue(gateChatStore.findChatInfoByGateIds(List.of(gateId), ownerUserId).isEmpty());
        UUID second = resolveOwnedConversation(gateId, null, "review");
        Assertions.assertNotEquals(first, second);
        Assertions.assertTrue(gateChatStore.history(gateId, ownerUserId).messages().isEmpty());
        Assertions.assertThrows(ConflictException.class,
                () -> gateChatStore.reset(gateId, ownerUserId, first));
        gateChatStore.acceptQuestion(second, ownerUserId, "second question", "first");
        gateChatStore.reset(gateId, firstOwner, first);
        var replacement = gateChatStore.history(gateId, firstOwner);
        Assertions.assertNotNull(replacement.conversationId());
        Assertions.assertNotEquals(first, replacement.conversationId());
        Assertions.assertTrue(replacement.messages().isEmpty());
        Assertions.assertThrows(ConflictException.class,
                () -> gateChatStore.reset(gateId, firstOwner, first));
        Assertions.assertEquals("second question", gateChatStore.history(gateId, ownerUserId).messages().getFirst().content());
        Assertions.assertEquals(second, gateChatStore.findChatInfoByGateIds(List.of(gateId), ownerUserId)
                .get(gateId).conversationId());
    }

    @Test
    void resetBlocksRunningTurnsUntilWorkerIncarnationIsReplaced() {
        UUID gateId = UUID.randomUUID();
        UUID chat = resolveOwnedConversation(gateId, null, "review");
        sessions.start(chat, "test", "native-session");
        sessions.beforePrompt(chat, "native-session", null, "in progress", 0);
        Assertions.assertEquals(owner.incarnationId(), jdbcTemplate.queryForObject(
                "SELECT sending_incarnation_id FROM assistant_agent_sessions WHERE conversation_id=?", UUID.class, chat));
        jdbcTemplate.update("UPDATE run_workers SET state='UNREACHABLE' WHERE worker_id=?", owner.workerId());
        Assertions.assertThrows(ConflictException.class, () -> gateChatStore.reset(gateId, ownerUserId, chat));
        Assertions.assertEquals(chat, gateChatStore.history(gateId, ownerUserId).conversationId());

        jdbcTemplate.update("UPDATE run_workers SET incarnation_id=?, state='READY' WHERE worker_id=?",
                UUID.randomUUID(), owner.workerId());
        gateChatStore.reset(gateId, ownerUserId, chat);
        Assertions.assertNotEquals(chat, gateChatStore.history(gateId, ownerUserId).conversationId());
        Assertions.assertThrows(ConflictException.class, () -> sessions.finishPrompt(chat, "native-session", "late", true));
        Assertions.assertEquals(0, count("assistant_agent_sessions"));
        Assertions.assertEquals(0, count("assistant_context_turns"));
    }

    @Test
    void deleteByGateIdsSoftDeletesConversationAndKeepsMessages() {
        UUID gateId = UUID.randomUUID();
        UUID conversationId = resolveOwnedConversation(gateId, null, "review");
        gateChatStore.acceptQuestion(conversationId, ownerUserId, "hello", null);
        gateChatStore.recordAnswer(conversationId, "hi", null, false);

        gateChatStore.deleteByGateIds(List.of(gateId));

        Assertions.assertEquals(0, count("gate_conversation_link"));
        Assertions.assertEquals(1, count("assistant_conversations"),
                "LC-1: the conversation row stays, soft-deleted");
        Assertions.assertEquals(2, count("assistant_chat_messages"),
                "LC-1: messages stay for audit");
        Integer marked = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM assistant_conversations WHERE deleted_at IS NOT NULL",
                Integer.class);
        Assertions.assertEquals(1, marked);
        Assertions.assertEquals(1, count("workspace_cleanup_jobs"));
        Assertions.assertEquals("/disposable/gate/assistant/" + conversationId, jdbcTemplate.queryForObject("""
                SELECT path FROM workspace_cleanup_jobs WHERE worker_id=?
                    AND target_kind='ASSISTANT_CONVERSATION' AND target_key=?
                """, String.class, owner.workerId(), conversationId.toString()));
    }

    @Test
    void rollbackRetainsGateBindingHistoryAndDoesNotEnqueueOwnerCleanup() {
        UUID gateId = UUID.randomUUID();
        UUID conversation = resolveOwnedConversation(gateId, null, "review");
        gateChatStore.acceptQuestion(conversation, ownerUserId, "retained question", null);

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            gateChatStore.deleteByGateIds(List.of(gateId));
            Assertions.assertEquals(1, count("workspace_cleanup_jobs"));
            Assertions.assertEquals(0, count("gate_conversation_link"));
            status.setRollbackOnly();
        });

        Assertions.assertEquals(0, count("workspace_cleanup_jobs"));
        Assertions.assertEquals(1, count("gate_conversation_link"));
        Assertions.assertEquals(List.of("retained question"), gateChatStore.history(gateId, ownerUserId).messages().stream()
                .map(GateChatMessageView::content).toList());
        Assertions.assertEquals(conversation, resolveOwnedConversation(gateId, null, "review"));
    }

    @Test
    void softDeletedGateConversationIsNotResurrectedOnNextAsk() {
        UUID gateId = UUID.randomUUID();
        UUID first = resolveOwnedConversation(gateId, null, "review");

        jdbcTemplate.update("UPDATE assistant_conversations SET deleted_at = ? WHERE id = ?",
                Timestamp.from(Instant.now()), first);

        UUID second = resolveOwnedConversation(gateId, null, "review");

        Assertions.assertNotEquals(first, second, "a soft-deleted gate chat must not be reused");
        Assertions.assertEquals(second, gateChatStore.history(gateId, ownerUserId).conversationId());
        Integer linkToSecond = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gate_conversation_link WHERE conversation_id = ?",
                Integer.class, second);
        Assertions.assertEquals(1, linkToSecond);
    }

    @Test
    void deleteByGateIdsIsNoOpForEmptyAndUnknownGateSet() {
        UUID gateId = UUID.randomUUID();
        UUID conversationId = resolveOwnedConversation(gateId, null, "review");
        gateChatStore.acceptQuestion(conversationId, ownerUserId, "persisted", null);

        // Empty set: no-op.
        gateChatStore.deleteByGateIds(List.of());
        Assertions.assertEquals(1, count("gate_conversation_link"));
        Assertions.assertEquals(1, count("assistant_conversations"));

        // Unknown gate id: existing data untouched.
        gateChatStore.deleteByGateIds(List.of(UUID.randomUUID()));
        Assertions.assertEquals(1, count("gate_conversation_link"));
        Assertions.assertEquals(1, count("assistant_conversations"));
        Assertions.assertEquals(1, count("assistant_chat_messages"));
    }

    @Test
    void findChatInfoByGateIdsReturnsActiveConversationsAndOmitsSoftDeleted() {
        UUID gateWithChat = UUID.randomUUID();
        UUID gateWithDeletedChat = UUID.randomUUID();
        UUID gateWithoutChat = UUID.randomUUID();
        UUID activeId = resolveOwnedConversation(
                gateWithChat, "{\"nodes\":[{\"id\":\"review\",\"title\":\"Review the change\"}]}", "review");
        UUID deletedId = resolveOwnedConversation(
                gateWithDeletedChat, null, "input");
        jdbcTemplate.update("UPDATE assistant_conversations SET deleted_at = ? WHERE id = ?",
                Timestamp.from(Instant.now()), deletedId);

        Map<UUID, GateChatInfoView> chatInfo = gateChatStore.findChatInfoByGateIds(
                List.of(gateWithChat, gateWithDeletedChat, gateWithoutChat), ownerUserId);

        Assertions.assertEquals(1, chatInfo.size());
        GateChatInfoView active = chatInfo.get(gateWithChat);
        Assertions.assertNotNull(active);
        Assertions.assertEquals(activeId, active.conversationId());
        Assertions.assertEquals("Review the change", active.title());
        Assertions.assertNull(chatInfo.get(gateWithDeletedChat));
        Assertions.assertNull(chatInfo.get(gateWithoutChat));
        Assertions.assertEquals(Map.of(), gateChatStore.findChatInfoByGateIds(List.of(), ownerUserId));
    }

    private UUID resolveOwnedConversation(UUID gateId, String snapshot, String nodeId) {
        UUID runId = runsByGate.get(gateId);
        if (runId == null) {
            runId = UUID.randomUUID();
            UUID executionId = UUID.randomUUID();
            jdbcTemplate.update("""
                    INSERT INTO runs(id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,status,
                        current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,worker_id)
                    VALUES (?,?,'main','test@1',?,'WAITING_GATE',?,'test','actor',now(),'gate-work',
                        'REQUIRE_ALL_GATES','RUN_CONSOLE',?)
                    """, runId, projectId, snapshot == null ? "{}" : snapshot, nodeId, owner.workerId());
            jdbcTemplate.update("""
                    INSERT INTO node_executions(id,run_id,node_id,node_kind,attempt_no,status,started_at)
                    VALUES (?,?,?,'human_input',1,'WAITING_GATE',now())
                    """, executionId, runId, nodeId);
            jdbcTemplate.update("""
                    INSERT INTO gate_instances(id,run_id,node_execution_id,node_id,gate_kind,status,opened_at)
                    VALUES (?,?,?,?,'HUMAN_INPUT','AWAITING_INPUT',now())
                    """, gateId, runId, executionId, nodeId);
            runsByGate.put(gateId, runId);
        }
        var run = RunEntity.builder().id(runId).flowSnapshotJson(snapshot).build();
        var gate = GateInstanceEntity.builder().id(gateId).runId(runId).nodeId(nodeId).build();
        return gateChatStore.resolveOwnedConversation(owner, run, gate, ownerUserId, () -> {});
    }

    private String titleOf(UUID conversationId) {
        return jdbcTemplate.queryForObject(
                "SELECT title FROM assistant_conversations WHERE id = ?",
                String.class, conversationId);
    }

    private int count(String table) {
        Integer c = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return c == null ? 0 : c;
    }
}
