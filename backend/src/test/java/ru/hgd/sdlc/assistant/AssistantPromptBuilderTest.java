package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.service.AssistantPageContextService;
import ru.hgd.sdlc.application.assistant.service.AssistantPromptBuilder;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.AuditQueryResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.service.RuntimeQueryService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssistantPromptBuilderTest {

    private AuthorizationService authorizationService;
    private RuntimeQueryService runtimeQueryService;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private ObjectMapper objectMapper;
    private PageSkillResolver pageSkillResolver;
    private AssistantPageContextService pageContextService;
    private AssistantPromptBuilder builder;

    @BeforeEach
    void setUp() {
        authorizationService = mock(AuthorizationService.class);
        runtimeQueryService = mock(RuntimeQueryService.class);
        nodeExecutionRepository = mock(ExecutionNodeExecutionRepository.class);
        objectMapper = new ObjectMapper();
        pageSkillResolver = mock(PageSkillResolver.class);
        pageContextService = mock(AssistantPageContextService.class);
        // No global guidance by default -> existing prompt-shape assertions stay valid.
        when(pageSkillResolver.globalGuidance()).thenReturn(Optional.empty());
        builder = new AssistantPromptBuilder(authorizationService, runtimeQueryService,
                nodeExecutionRepository, objectMapper, pageSkillResolver, pageContextService);
    }

    // -------------------- THE IDOR INVARIANT --------------------

    @Test
    void forbiddenRunAbortsBeforeAnyFetch() {
        UUID runId = UUID.randomUUID();
        User user = user();
        ChatContext context = runContext(runId);

        when(authorizationService.requireRunView(runId, user))
                .thenThrow(new ForbiddenException("not allowed"));

        ForbiddenException ex = assertThrows(ForbiddenException.class,
                () -> builder.build(List.of(), context, user));

        // The denial must surface unchanged.
        assertTrue(ex.getMessage().contains("not allowed"));
        // ... and NO fetch may have happened.
        verify(runtimeQueryService, never()).findCurrentGate(any());
        verify(runtimeQueryService, never())
                .findAuditEvents(any(), any(), any(), any(), any(), anyInt());
        verify(runtimeQueryService, never()).findNodeLog(any(), any(), anyLong());
        verify(nodeExecutionRepository, never())
                .findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(any(), any());
    }

    // -------------------- happy path --------------------

    @Test
    void inlinesRunProjectAndAuditAndRedactsFreeText() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID nodeExecId = UUID.randomUUID();
        User user = user();

        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.RUNNING)
                .currentNodeId("node-1").flowCanonicalName("flow-A")
                .aiSessionMode(AiSessionMode.SHARED_RUN_SESSION)
                .targetBranch("main").createdAt(Instant.now())
                .build();
        Project project = Project.builder()
                .id(projectId).name("MyProject").status(ProjectStatus.ACTIVE).build();
        NodeExecutionEntity nodeExec = NodeExecutionEntity.builder()
                .id(nodeExecId).runId(runId).nodeId("node-1").nodeKind("ai")
                .attemptNo(1).status(NodeExecutionStatus.SUCCEEDED).startedAt(Instant.now())
                .build();

        when(authorizationService.requireRunView(runId, user)).thenReturn(run);
        when(authorizationService.requireProjectView(projectId, user)).thenReturn(project);
        when(runtimeQueryService.findCurrentGate(any())).thenReturn(Optional.empty());
        when(runtimeQueryService.findAuditEvents(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(new AuditQueryResult(List.of(), null, false));
        when(nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(eq(runId), eq("node-1")))
                .thenReturn(Optional.of(nodeExec));
        // node log carries a secret -> must be redacted in the output.
        when(runtimeQueryService.findNodeLog(any(), any(), anyLong()))
                .thenReturn(new NodeLogResult("token=sk-ant-abcdefghijklmnopqrstuvwxyz", 0L, false));

        // a change whose JSON carries a secret -> must be redacted too.
        var changeJson = objectMapper.valueToTree(
                java.util.Map.of("secret", "sk-ant-qrstuvwxyz1234567890"));
        ChatContext context = new ChatContext(
                "why did the run pause?",
                new ChatContext.UiContext(AssistantScreen.RUN_CONSOLE, "/runs/" + runId, "view", null, null),
                List.of(new ChatContext.EntityId("RUN", runId.toString(), null)),
                List.of(new ChatContext.EntityChange(
                        new ChatContext.EntityId("SKILL", "skill-1", null),
                        null, changeJson, List.of("body"), true)));

        String composed = builder.build(List.of(), context, user);

        // run + project + flow + node appear.
        assertTrue(composed.contains("MyProject"), "project name must appear: " + composed);
        assertTrue(composed.contains("flow-A"), composed);
        assertTrue(composed.contains("node-1"), composed);
        assertTrue(composed.contains("RUN_CONSOLE"), composed);
        // redaction applied (node log + change).
        assertTrue(composed.contains("[REDACTED:api_key]"), composed);
        assertFalse(composed.contains("sk-ant-abcdef"), "raw node-log secret must be gone: " + composed);
        assertFalse(composed.contains("sk-ant-qrstuvwx"), "raw change secret must be gone: " + composed);
        // the change's dirty field is surfaced.
        assertTrue(composed.contains("dirty=body"), composed);
        // fences well-formed.
        assertWellFormedFences(composed);
    }

    // -------------------- unknown entity_id types are skipped --------------------

    @Test
    void unknownEntityIdTypesAreSkippedWithoutFetch() {
        User user = user();
        ChatContext context = new ChatContext(
                "hello",
                new ChatContext.UiContext(AssistantScreen.SKILLS, "/skills", "view", null, null),
                List.of(
                        new ChatContext.EntityId("GATE", UUID.randomUUID().toString(), null),
                        new ChatContext.EntityId("SKILL", "skill-7", null)),
                List.of());

        String composed = assertDoesNotThrow(() -> builder.build(List.of(), context, user));

        verify(authorizationService, never()).requireRunView(any(), any());
        verify(authorizationService, never()).requireProjectView(any(), any());
        verify(runtimeQueryService, never()).findCurrentGate(any());
        verify(runtimeQueryService, never())
                .findAuditEvents(any(), any(), any(), any(), any(), anyInt());
        // no page_data blocks at all when no RUN/PROJECT was authorized.
        assertEquals(0, countOccurrences(composed, "<page_data"), composed);
        assertTrue(composed.contains("Unsaved changes: none"), composed);
    }

    // -------------------- per-block ceiling: truncate inside the fence --------------------

    @Test
    void overLargeBlockIsTruncatedInsideFenceWithClosingTag() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        User user = user();

        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.WAITING_GATE)
                .currentNodeId(null).flowCanonicalName("flow-B")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .targetBranch("main").createdAt(Instant.now())
                .build();
        Project project = Project.builder()
                .id(projectId).name("P").status(ProjectStatus.ACTIVE).build();

        // 25 events with a 1200-char actor id -> audit JSON body well over the 24 KiB ceiling.
        List<AuditEventEntity> fat = new java.util.ArrayList<>();
        for (int i = 0; i < 25; i++) {
            fat.add(AuditEventEntity.builder()
                    .id(UUID.randomUUID()).runId(runId).sequenceNo(i)
                    .eventType("NODE_LOG").eventTime(Instant.now())
                    .actorType(ActorType.SYSTEM).actorId("x".repeat(1200))
                    .build());
        }

        when(authorizationService.requireRunView(runId, user)).thenReturn(run);
        when(authorizationService.requireProjectView(projectId, user)).thenReturn(project);
        when(runtimeQueryService.findCurrentGate(any())).thenReturn(Optional.empty());
        when(runtimeQueryService.findAuditEvents(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(new AuditQueryResult(fat, null, false));

        ChatContext context = runContext(runId);
        String composed = builder.build(List.of(), context, user);

        assertTrue(composed.contains("{\"truncated\":\"payload too large after cap\"}"), composed);
        // the raw fat payload is gone (replaced wholesale).
        assertFalse(composed.contains("x".repeat(1200)), composed);
        // closing tag present after truncation -> fences still balanced.
        assertWellFormedFences(composed);
    }

    // -------------------- Run-Info tab fields are inlined (free-text redacted) --------------------

    @Test
    void runInfoFieldsAreInlinedAndFreeTextIsRedacted() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        User user = user();

        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.RUNNING)
                .currentNodeId(null).flowCanonicalName("flow-A")
                .featureRequest("please fix the bug")
                .targetBranch("main").workBranch("run/abc")
                .publishMode(RunPublishMode.LOCAL)
                .errorCode("CHECKOUT_FAILED")
                .errorMessage("git clone failed; token=sk-ant-zzztopsecretvalue")
                .acpProcessCommand("claude --key sk-ant-abcdefghijklmnop")
                .acpProcessPid(4242L)
                .startedAt(Instant.now()).finishedAt(Instant.now())
                .createdAt(Instant.now())
                .build();
        Project project = Project.builder().id(projectId).name("P").status(ProjectStatus.ACTIVE).build();

        when(authorizationService.requireRunView(runId, user)).thenReturn(run);
        when(authorizationService.requireProjectView(projectId, user)).thenReturn(project);
        when(runtimeQueryService.findCurrentGate(any())).thenReturn(Optional.empty());
        when(runtimeQueryService.findAuditEvents(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(new AuditQueryResult(List.of(), null, false));

        String composed = builder.build(List.of(), runContext(runId), user);

        // Run-Info tab fields appear.
        assertTrue(composed.contains("run/abc"), "workBranch must appear: " + composed);
        assertTrue(composed.contains("CHECKOUT_FAILED"), composed);
        assertTrue(composed.contains("please fix the bug"), composed);
        assertTrue(composed.contains("LOCAL"), "publishMode must appear: " + composed);
        // Free-text fields are redacted.
        assertTrue(composed.contains("[REDACTED:api_key]"), composed);
        assertFalse(composed.contains("sk-ant-zzztop"), "errorMessage secret must be gone: " + composed);
        assertFalse(composed.contains("sk-ant-abcdefghijklmno"), "acpProcessCommand secret must be gone: " + composed);
        assertWellFormedFences(composed);
    }

    // -------------------- audit: 10 latest with payload details + correlation ids --------------------

    @Test
    void auditEventsInlinePayloadDetailsAndCorrelationIds() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID nodeExecId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        User user = user();

        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.WAITING_GATE)
                .currentNodeId("approve").flowCanonicalName("flow-A")
                .createdAt(Instant.now()).build();
        Project project = Project.builder().id(projectId).name("P").status(ProjectStatus.ACTIVE).build();

        AuditEventEntity ev = AuditEventEntity.builder()
                .id(UUID.randomUUID()).runId(runId)
                .nodeExecutionId(nodeExecId).gateId(gateId)
                .sequenceNo(7L).eventType("GATE_OPENED")
                .eventTime(Instant.now()).actorType(ActorType.SYSTEM).actorId("system")
                .payloadJson("{\"decision\":\"approve\",\"note\":\"token=sk-ant-auditsecretvalue\"}")
                .build();

        when(authorizationService.requireRunView(runId, user)).thenReturn(run);
        when(authorizationService.requireProjectView(projectId, user)).thenReturn(project);
        when(runtimeQueryService.findCurrentGate(any())).thenReturn(Optional.empty());
        when(runtimeQueryService.findAuditEvents(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(new AuditQueryResult(List.of(ev), null, false));
        // no node log for this run -> audit is the focus
        when(nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(any(), any()))
                .thenReturn(Optional.empty());

        String composed = builder.build(List.of(), runContext(runId), user);

        assertTrue(composed.contains("GATE_OPENED"), composed);
        assertTrue(composed.contains(nodeExecId.toString()), "nodeExecutionId must appear: " + composed);
        assertTrue(composed.contains(gateId.toString()), "gateId must appear: " + composed);
        assertTrue(composed.contains("approve"), "payload detail must be inlined: " + composed);
        // secret inside the audit payload is redacted, raw form gone.
        assertTrue(composed.contains("[REDACTED:api_key]"), composed);
        assertFalse(composed.contains("sk-ant-auditsecret"), composed);
        assertWellFormedFences(composed);
    }

    // -------------------- per-session body-hash dedup --------------------

    @Test
    void dedupSkipsUnchangedBlocksAndReEmitsOnBodyChange() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        User user = user();

        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.RUNNING)
                .currentNodeId(null) // keep node-log out of the way
                .flowCanonicalName("flow-A")
                .createdAt(Instant.now())
                .build();
        Project project = Project.builder()
                .id(projectId).name("P").status(ProjectStatus.ACTIVE).build();

        when(authorizationService.requireRunView(runId, user)).thenReturn(run);
        when(authorizationService.requireProjectView(projectId, user)).thenReturn(project);
        when(runtimeQueryService.findCurrentGate(any())).thenReturn(Optional.empty());
        when(runtimeQueryService.findAuditEvents(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(new AuditQueryResult(List.of(), null, false));

        ChatContext context = runContext(runId);
        SimpleDedup dedup = new SimpleDedup();

        // First build on a warm session: RUN + PROJECT + AUDIT emitted
        // (no GATE: findCurrentGate empty; no NODE_LOG: currentNodeId null).
        String composed1 = builder.build(List.of(), context, user, dedup);
        int count1 = countOccurrences(composed1, "<page_data");
        assertEquals(3, count1, "first build emits RUN/PROJECT/AUDIT: " + composed1);
        assertWellFormedFences(composed1);

        // Second build, SAME run + SAME dedup view -> every block already seen
        // -> all skipped (warm-session re-injection suppressed, no budget used).
        String composed2 = builder.build(List.of(), context, user, dedup);
        int count2 = countOccurrences(composed2, "<page_data");
        assertEquals(0, count2, "unchanged blocks must be skipped on warm session: " + composed2);

        // Mutate the run so the RUN block body changes -> its hash changes ->
        // RUN re-emits. PROJECT and AUDIT bodies are unchanged -> still seen
        // -> skipped. So only the changed RUN block re-injects.
        run.setStatus(RunStatus.WAITING_GATE);
        String composed3 = builder.build(List.of(), context, user, dedup);
        int count3 = countOccurrences(composed3, "<page_data");
        assertEquals(1, count3, "only the changed RUN block re-emits: " + composed3);
        assertTrue(composed3.contains("WAITING_GATE"), "re-emitted RUN carries new status: " + composed3);
        assertWellFormedFences(composed3);
    }

    // -------------------- global skill guidance injection + dedup --------------------

    @Test
    void pageSkillGuidanceIsInjectedOutsideFenceAndDedupedPerSession() {
        when(pageSkillResolver.globalGuidance()).thenReturn(Optional.of("PAGE-SKILL-MARKER"));
        User user = user();
        // No RUN/PROJECT entity ids -> no <page_data> blocks, so the only injected
        // block is the skill guidance: isolates the GUIDANCE section + its dedup.
        ChatContext context = new ChatContext(
                "help",
                new ChatContext.UiContext(AssistantScreen.RUN_CONSOLE, "/runs", "view", null, null),
                List.of(),
                List.of());

        // First build on a warm session: guidance emitted and recorded.
        SimpleDedup dedup = new SimpleDedup();
        String composed1 = builder.build(List.of(), context, user, dedup);
        assertTrue(composed1.contains("## ASSISTANT GUIDANCE FOR THIS PAGE"), composed1);
        assertTrue(composed1.contains("PAGE-SKILL-MARKER"), composed1);
        // Guidance is OUTSIDE the page_data fence: it must not add a data block.
        assertEquals(0, countOccurrences(composed1, "<page_data"), composed1);

        // Second build, SAME dedup view -> skill body hash already seen -> SKIPPED.
        String composed2 = builder.build(List.of(), context, user, dedup);
        assertFalse(composed2.contains("PAGE-SKILL-MARKER"),
                "warm session must skip unchanged skill guidance: " + composed2);
        assertFalse(composed2.contains("## ASSISTANT GUIDANCE FOR THIS PAGE"), composed2);

        // Null dedup (cold / no-dedup path) -> always re-emitted.
        String composed3 = builder.build(List.of(), context, user);
        assertTrue(composed3.contains("PAGE-SKILL-MARKER"),
                "null dedup must always emit the skill: " + composed3);
        assertTrue(composed3.contains("## ASSISTANT GUIDANCE FOR THIS PAGE"), composed3);
    }

    // -------------------- screen-keyed service blocks are fenced as page_data --------------------

    @Test
    void screenContextServiceBlocksAreFencedAsPageData() {
        User user = user();
        ChatContext context = new ChatContext(
                "which flow should I run?",
                new ChatContext.UiContext(AssistantScreen.RUN_LAUNCH, "/run-launch", "view", null, null),
                List.of(),
                List.of());
        when(pageContextService.resolve(AssistantScreen.RUN_LAUNCH, context, user))
                .thenReturn(List.of(new AssistantPageContextService.ContextBlock(
                        "LAUNCH_COMPOSER", "launch", "{\"marker\":\"LAUNCH_BODY\"}")));

        String composed = builder.build(List.of(), context, user);

        assertTrue(composed.contains("LAUNCH_COMPOSER"), "service block source must appear: " + composed);
        assertTrue(composed.contains("LAUNCH_BODY"), "service block body must be fenced in: " + composed);
        assertWellFormedFences(composed);
    }

    // -------------------- run-console enrichment: node-execution timeline --------------------

    @Test
    void runConsoleInlinesNodeExecutionTimeline() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        User user = user();

        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.RUNNING)
                .currentNodeId(null).flowCanonicalName("flow-A")
                .createdAt(Instant.now()).build();
        Project project = Project.builder().id(projectId).name("P").status(ProjectStatus.ACTIVE).build();
        NodeExecutionEntity exec = NodeExecutionEntity.builder()
                .id(UUID.randomUUID()).runId(runId).nodeId("node-2").nodeKind("command")
                .attemptNo(1).status(NodeExecutionStatus.FAILED)
                .startedAt(Instant.now()).finishedAt(Instant.now())
                .errorCode("CMD_FAIL").build();

        when(authorizationService.requireRunView(runId, user)).thenReturn(run);
        when(authorizationService.requireProjectView(projectId, user)).thenReturn(project);
        when(runtimeQueryService.findCurrentGate(any())).thenReturn(Optional.empty());
        when(runtimeQueryService.findAuditEvents(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(new AuditQueryResult(List.of(), null, false));
        when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(exec));

        String composed = builder.build(List.of(), runContext(runId), user);

        assertTrue(composed.contains("NODE_EXECUTIONS"), "timeline block must emit: " + composed);
        assertTrue(composed.contains("node-2"), composed);
        assertTrue(composed.contains("CMD_FAIL"), composed);
        assertWellFormedFences(composed);
    }

    /** Minimal in-memory {@link ContextDedup} (HashSet-backed) for builder tests. */
    private static final class SimpleDedup implements ContextDedup {
        private final Set<String> seen = new HashSet<>();

        @Override
        public boolean seen(String hash) {
            return hash != null && seen.contains(hash);
        }

        @Override
        public void record(String hash) {
            if (hash != null) {
                seen.add(hash);
            }
        }
    }

    // -------------------- helpers --------------------

    private static User user() {
        return User.builder().id(UUID.randomUUID()).build();
    }

    private static ChatContext runContext(UUID runId) {
        return new ChatContext(
                "status?",
                new ChatContext.UiContext(AssistantScreen.RUN_CONSOLE, "/runs/" + runId, "view", null, null),
                List.of(new ChatContext.EntityId("RUN", runId.toString(), null)),
                List.of());
    }

    private static void assertWellFormedFences(String s) {
        int open = countOccurrences(s, "<page_data");
        int close = countOccurrences(s, "</page_data>");
        assertTrue(open >= 1, "expected at least one page_data block: " + s);
        assertEquals(open, close, "every <page_data> must have a matching </page_data>: " + s);
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while (true) {
            int at = haystack.indexOf(needle, idx);
            if (at < 0) {
                return count;
            }
            count++;
            idx = at + needle.length();
        }
    }
}
