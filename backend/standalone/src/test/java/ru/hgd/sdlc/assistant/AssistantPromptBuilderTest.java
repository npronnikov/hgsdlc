package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.model.ChatChange;
import ru.hgd.sdlc.application.assistant.service.AssistantPageContextService;
import ru.hgd.sdlc.application.assistant.service.AssistantPromptBuilder;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;
import ru.hgd.sdlc.application.assistant.service.PromptAssembler;
import ru.hgd.sdlc.application.assistant.service.RunContextFetcher;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.execution.result.AuditQueryResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.port.in.RuntimeReadViews;
import ru.hgd.sdlc.application.execution.port.in.AssistantRunWorkspaceContext;
import ru.hgd.sdlc.application.execution.port.in.RunAttemptContextViews;
import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssistantPromptBuilderTest {

    private AuthorizationService authorizationService;
    private ProjectAccess projectAccess;
    private RuntimeReadViews readViews;
    private AssistantRunWorkspaceContext workspace;
    private RunAttemptContextViews attemptViews;
    private ObjectMapper objectMapper;
    private PageSkillResolver pageSkillResolver;
    private SettingsService settingsService;
    private AssistantPageContextService pageContextService;
    private AssistantPromptBuilder builder;

    @BeforeEach
    void setUp() {
        authorizationService = mock(AuthorizationService.class);
        projectAccess = mock(ProjectAccess.class);
        readViews = mock(RuntimeReadViews.class);
        workspace = mock(AssistantRunWorkspaceContext.class);
        attemptViews = mock(RunAttemptContextViews.class);
        objectMapper = new ObjectMapper();
        pageSkillResolver = mock(PageSkillResolver.class);
        settingsService = mock(SettingsService.class);
        pageContextService = mock(AssistantPageContextService.class);
        // No global guidance by default -> existing prompt-shape assertions stay valid.
        when(pageSkillResolver.globalGuidance()).thenReturn(Optional.empty());
        RunContextFetcher fetcher = new RunContextFetcher(authorizationService, projectAccess, readViews, workspace,
                attemptViews, objectMapper);
        PromptAssembler assembler = new PromptAssembler(pageSkillResolver, settingsService);
        builder = new AssistantPromptBuilder(fetcher, assembler, pageContextService, authorizationService);
    }

    // -------------------- THE IDOR INVARIANT --------------------

    @Test
    void forbiddenRunAbortsBeforeAnyFetch() {
        UUID runId = UUID.randomUUID();
        User user = user();
        ChatContext context = runContext(runId);

        when(authorizationService.requireRunViewSnapshot(runId, user))
                .thenThrow(new ForbiddenException("not allowed"));

        ForbiddenException ex = assertThrows(ForbiddenException.class,
                () -> builder.build(List.of(), context, user));

        // The denial must surface unchanged.
        assertTrue(ex.getMessage().contains("not allowed"));
        // ... and NO fetch may have happened.
        verify(readViews, never()).findCurrentGateView(any());
        verify(readViews, never())
                .findAuditPage(any(), any(), any(), any(), any(), anyInt());
        verify(workspace, never()).findNodeLog(any(), any(), anyLong());
        verify(attemptViews, never())
                .findLatestAttemptView(any(), any());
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

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));
        when(attemptViews.findLatestAttemptView(eq(runId), eq("node-1")))
                .thenReturn(Optional.of(RuntimeViewMapper.node(nodeExec)));
        // node log carries a secret -> must be redacted in the output.
        when(workspace.findNodeLog(any(), any(), anyLong()))
                .thenReturn(new NodeLogResult("token=sk-ant-abcdefghijklmnopqrstuvwxyz", 0L, false));

        // a change whose JSON carries a secret -> must be redacted too.
        when(pageSkillResolver.stemsForScreen(eq(AssistantScreen.RUN_CONSOLE), anyBoolean())).thenReturn(List.of(
                "run", "run-status-triage", "run-node-error-codes", "run-publish-codes", "run-actions-and-symptoms"));
        ChatContext context = new ChatContext(
                "why did the run pause?",
                new ChatContext.UiContext(AssistantScreen.RUN_CONSOLE, "/runs/" + runId, "view", null),
                List.of(new ChatContext.EntityId("RUN", runId.toString())));

        String composed = builder.build(List.of(), context, user);

        // run + project + flow + node appear.
        assertTrue(composed.contains("MyProject"), "project name must appear: " + composed);
        assertTrue(composed.contains("flow-A"), composed);
        assertTrue(composed.contains("node-1"), composed);
        assertTrue(composed.contains("RUN_CONSOLE"), composed);
        // redaction applied to the node-log free text.
        assertTrue(composed.contains("[REDACTED:api_key]"), composed);
        assertFalse(composed.contains("sk-ant-abcdef"), "raw node-log secret must be gone: " + composed);
        // per-screen skill hint names only the relevant stems, outside page_data.
        assertTrue(composed.contains("Relevant skills for THIS screen (RUN_CONSOLE)"), composed);
        assertTrue(composed.contains("run-status-triage"), composed);
        // fences well-formed.
        assertWellFormedFences(composed);
    }

    // -------------------- unknown entity_id types are skipped --------------------

    @Test
    void unknownEntityIdTypesAreSkippedWithoutFetch() {
        User user = user();
        ChatContext context = new ChatContext(
                "hello",
                new ChatContext.UiContext(AssistantScreen.SKILLS, "/skills", "view", null),
                List.of(
                        new ChatContext.EntityId("GATE", UUID.randomUUID().toString()),
                        new ChatContext.EntityId("SKILL", "skill-7")));

        String composed = assertDoesNotThrow(() -> builder.build(List.of(), context, user));

        verify(authorizationService, never()).requireRunViewSnapshot(any(), any());
        verify(projectAccess, never()).requireProjectView(any(), any());
        verify(readViews, never()).findCurrentGateView(any());
        verify(readViews, never())
                .findAuditPage(any(), any(), any(), any(), any(), anyInt());
        // no page_data blocks at all when no RUN/PROJECT was authorized.
        assertEquals(0, countOccurrences(composed, "<page_data"), composed);
    }

    @Test
    void promptPinsReplyLanguageFromRuntimeSettings() {
        when(settingsService.getPromptLanguage()).thenReturn("ru");
        ChatContext context = new ChatContext(
                "привет",
                new ChatContext.UiContext(AssistantScreen.SKILLS, "/skills", "view", null),
                List.of());

        String composed = builder.build(List.of(), context, user());

        assertTrue(composed.contains("in Russian"), composed);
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

        // 25 events with a 3000-char actor id -> even the failure-first-selected 10
        // produce an audit JSON body well over the 24 KiB ceiling.
        List<AuditEventEntity> fat = new java.util.ArrayList<>();
        for (int i = 0; i < 25; i++) {
            fat.add(AuditEventEntity.builder()
                    .id(UUID.randomUUID()).runId(runId).sequenceNo(i)
                    .eventType("NODE_LOG").eventTime(Instant.now())
                    .actorType(ActorType.SYSTEM).actorId("x".repeat(3000))
                    .build());
        }

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(fat, null, false)));

        ChatContext context = runContext(runId);
        String composed = builder.build(List.of(), context, user);

        // Over-large structured body is HEAD-capped (keeps a valid prefix), not
        // dropped wholesale: the truncation marker sits inside the fence.
        assertTrue(composed.contains("…[truncated]"), composed);
        // the head of the structured audit content is preserved.
        assertTrue(composed.contains("\"events\""), composed);
        // the tail is cut: not all 25 events survive the head-cap.
        assertTrue(countOccurrences(composed, "NODE_LOG") < 25, composed);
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

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));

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

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(ev), null, false)));
        // no node log for this run -> audit is the focus
        when(attemptViews.findLatestAttemptView(any(), any()))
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

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));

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

    // -------------------- #17: per-turn block counters --------------------

    @Test
    void buildWithCountsReportsInlinedThenDeduped() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        User user = user();

        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.RUNNING)
                .currentNodeId(null)
                .flowCanonicalName("flow-A")
                .createdAt(Instant.now())
                .build();
        Project project = Project.builder()
                .id(projectId).name("P").status(ProjectStatus.ACTIVE).build();

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));

        ChatContext context = runContext(runId);
        SimpleDedup dedup = new SimpleDedup();

        // Cold turn: RUN/PROJECT/AUDIT all freshly inlined, nothing deduped.
        AssistantPromptBuilder.BuildResult first = builder.buildWithCounts(List.of(), context, user, dedup);
        assertEquals(3, first.inlinedBlocks(), "cold turn inlines RUN/PROJECT/AUDIT: " + first);
        assertEquals(0, first.dedupedBlocks(), "cold turn dedupes nothing: " + first);

        // Warm turn: same run row -> the run-fetch freshness gate skips the heavy chain; the
        // cheap head blocks (RUN/PROJECT) are still attempted and deduped, none inlined.
        AssistantPromptBuilder.BuildResult second = builder.buildWithCounts(List.of(), context, user, dedup);
        assertEquals(0, second.inlinedBlocks(), "warm turn inlines nothing: " + second);
        assertEquals(2, second.dedupedBlocks(), "warm turn dedupes the attempted RUN/PROJECT blocks: " + second);

        // Mutate the run -> RUN body changes and re-inlines; PROJECT/AUDIT stay deduped.
        run.setStatus(RunStatus.WAITING_GATE);
        AssistantPromptBuilder.BuildResult third = builder.buildWithCounts(List.of(), context, user, dedup);
        assertEquals(1, third.inlinedBlocks(), "only the changed RUN block re-inlines: " + third);
        assertEquals(2, third.dedupedBlocks(), "PROJECT/AUDIT stay deduped: " + third);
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
                new ChatContext.UiContext(AssistantScreen.RUN_CONSOLE, "/runs", "view", null),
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
                new ChatContext.UiContext(AssistantScreen.RUN_LAUNCH, "/run-launch", "view", null),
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

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));
        when(attemptViews.findRecentAttemptViews(eq(runId), anyInt())).thenReturn(List.of(RuntimeViewMapper.node(exec)));

        String composed = builder.build(List.of(), runContext(runId), user);

        assertTrue(composed.contains("NODE_EXECUTIONS"), "timeline block must emit: " + composed);
        assertTrue(composed.contains("node-2"), composed);
        assertTrue(composed.contains("CMD_FAIL"), composed);
        assertWellFormedFences(composed);
    }

    // -------------------- context sufficiency on failures --------------------

    @Test
    void nodeExecutionsInlineFailureDetailsAndRedactThem() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        User user = user();

        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.FAILED)
                .currentNodeId(null).flowCanonicalName("flow-A")
                .createdAt(Instant.now()).build();
        Project project = Project.builder().id(projectId).name("P").status(ProjectStatus.ACTIVE).build();
        NodeExecutionEntity exec = NodeExecutionEntity.builder()
                .id(UUID.randomUUID()).runId(runId).nodeId("node-2").nodeKind("command")
                .attemptNo(1).status(NodeExecutionStatus.FAILED)
                .startedAt(Instant.now()).finishedAt(Instant.now())
                .errorCode("COMMAND_EXECUTION_FAILED")
                .errorMessage("git boom; token=sk-ant-abcdefghijklmnop")
                .stepSummaryJson("{\"route\":\"done\"}")
                .agentSessionId("sess-42")
                .effectiveModel("claude-sonnet-5")
                .build();

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));
        when(attemptViews.findRecentAttemptViews(eq(runId), anyInt())).thenReturn(List.of(RuntimeViewMapper.node(exec)));

        String composed = builder.build(List.of(), runContext(runId), user);

        assertTrue(composed.contains("claude-sonnet-5"), "effectiveModel must appear: " + composed);
        assertTrue(composed.contains("sess-42"), composed);
        // stepSummary is embedded as a JSON string value, so inner quotes come escaped.
        assertTrue(composed.contains("\\\"route\\\":\\\"done\\\""), composed);
        assertTrue(composed.contains("git boom"), composed);
        assertTrue(composed.contains("[REDACTED:api_key]"), composed);
        assertFalse(composed.contains("sk-ant-abcdefghijklmno"), "node errorMessage secret must be gone: " + composed);
        assertWellFormedFences(composed);
    }

    @Test
    void nodeLogIsReadFromLastFailedCommandNodeNotMovedOnCurrentNode() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID failedExecId = UUID.randomUUID();
        User user = user();

        // After a failure the currentNodeId already moved on to terminal.
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.FAILED)
                .currentNodeId("terminal").flowCanonicalName("flow-A")
                .createdAt(Instant.now()).build();
        Project project = Project.builder().id(projectId).name("P").status(ProjectStatus.ACTIVE).build();
        NodeExecutionEntity aiOk = NodeExecutionEntity.builder()
                .id(UUID.randomUUID()).runId(runId).nodeId("node-1").nodeKind("ai")
                .attemptNo(1).status(NodeExecutionStatus.SUCCEEDED).startedAt(Instant.now()).build();
        NodeExecutionEntity cmdFailed = NodeExecutionEntity.builder()
                .id(failedExecId).runId(runId).nodeId("node-2").nodeKind("command")
                .attemptNo(1).status(NodeExecutionStatus.FAILED)
                .startedAt(Instant.now()).finishedAt(Instant.now())
                .errorCode("COMMAND_EXECUTION_FAILED").build();

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));
        when(attemptViews.findRecentAttemptViews(eq(runId), anyInt())).thenReturn(List.of(RuntimeViewMapper.node(aiOk), RuntimeViewMapper.node(cmdFailed)));
        when(workspace.findNodeLog(runId, failedExecId, 0L))
                .thenReturn(new NodeLogResult("checkout: repository not found", 0L, false));

        String composed = builder.build(List.of(), runContext(runId), user);

        assertTrue(composed.contains("NODE_LOG"), composed);
        assertTrue(composed.contains("repository not found"), "failed node log must be inlined: " + composed);
        // the currentNodeId fallback must not even be consulted
        verify(attemptViews, never())
                .findLatestAttemptView(any(), any());
        assertWellFormedFences(composed);
    }

    @Test
    void supersededFailureDoesNotOverrideCurrentNodeLog() {
        UUID runId = UUID.randomUUID();
        User user = user();
        var run = RunEntity.builder().id(runId).status(RunStatus.RUNNING).currentNodeId("ai").build();
        var old = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId("cmd")
                .nodeKind("command").currentLine(false).status(NodeExecutionStatus.FAILED).build();
        var current = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId("ai")
                .nodeKind("ai").currentLine(true).status(NodeExecutionStatus.RUNNING).build();
        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(attemptViews.findRecentAttemptViews(eq(runId), anyInt())).thenReturn(List.of(RuntimeViewMapper.node(old), RuntimeViewMapper.node(current)));
        when(attemptViews.findLatestAttemptView(runId, "ai")).thenReturn(Optional.of(RuntimeViewMapper.node(current)));
        when(workspace.findNodeLog(runId, current.getId(), 0L)).thenReturn(new NodeLogResult("current progress", 0L, false));
        String composed = builder.build(List.of(), runContext(runId), user);
        assertTrue(composed.contains("current progress"));
        assertTrue(composed.contains("\"currentLine\":false"));
        verify(workspace, never()).findNodeLog(runId, old.getId(), 0L);
    }

    private ChatContext debugSelection(UUID runId, UUID executionId) {
        return new ChatContext("explain this attempt", new ChatContext.UiContext(AssistantScreen.FLOW_DEBUG, "/flow-debug", "view", null),
                List.of(new ChatContext.EntityId("RUN", runId.toString())),
                List.of(new ChatChange(null, "ai", List.of(), executionId.toString(), "flow@1.2", false, "graph")));
    }

    @Test
    void changingSelectedAttemptRefreshesWarmSessionAndLabelsHistoricalLog() {
        UUID runId = UUID.randomUUID();
        User user = user();
        var run = RunEntity.builder().id(runId).debugMode(true).status(RunStatus.FAILED).currentNodeId("ai").build();
        var first = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId("ai")
                .nodeKind("ai").currentLine(false).attemptNo(1).status(NodeExecutionStatus.FAILED).build();
        var second = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId("ai")
                .nodeKind("ai").currentLine(true).attemptNo(2).status(NodeExecutionStatus.FAILED).build();
        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(attemptViews.findAttemptView(first.getId(), runId)).thenReturn(Optional.of(RuntimeViewMapper.node(first)));
        when(attemptViews.findAttemptView(second.getId(), runId)).thenReturn(Optional.of(RuntimeViewMapper.node(second)));
        when(workspace.findNodeLog(runId, first.getId(), 0L)).thenReturn(new NodeLogResult("old selected log", 0L, false));
        when(workspace.findNodeLog(runId, second.getId(), 0L)).thenReturn(new NodeLogResult("new selected log", 0L, false));
        ContextDedup dedup = new ContextDedup() {
            private final Set<String> seen = new HashSet<>();
            public boolean seen(String hash) { return seen.contains(hash); }
            public void record(String hash, int chars) { seen.add(hash); }
            public boolean shouldSkipRun(String hash) { return seen.contains(hash); }
            public void recordRun(String hash) { seen.add(hash); }
        };
        String old = builder.build(List.of(), debugSelection(runId, first.getId()), user, dedup);
        String current = builder.build(List.of(), debugSelection(runId, second.getId()), user, dedup);
        assertTrue(old.contains("old selected log"));
        assertTrue(old.contains("\"currentLine\":false"));
        assertTrue(current.contains("new selected log"));
        assertTrue(current.contains("\"selection\":\"selected\""));
        String revisited = builder.build(List.of(), debugSelection(runId, first.getId()), user, dedup);
        assertTrue(revisited.contains("old selected log"), "returning to an earlier selection must replace the latest context");
    }

    @Test
    void foreignSelectedAttemptNeverFetchesItsLogOrFallsBackSilently() {
        UUID runId = UUID.randomUUID();
        UUID foreign = UUID.randomUUID();
        User user = user();
        when(authorizationService.requireRunViewSnapshot(runId, user)).thenReturn(RuntimeViewMapper.run(
                RunEntity.builder().id(runId).debugMode(true).status(RunStatus.FAILED).currentNodeId("ai").build()));
        when(attemptViews.findAttemptView(foreign, runId)).thenReturn(Optional.empty());
        String composed = builder.build(List.of(), debugSelection(runId, foreign), user);
        assertTrue(composed.contains("SELECTED_ATTEMPT_UNAVAILABLE"));
        verify(workspace, never()).findNodeLog(any(), any(), anyLong());
        verify(attemptViews, never()).findLatestAttemptView(any(), any());
    }

    // -------------------- redact must run BEFORE every cap/tail window --------------------

    private static final String PEM_KEY = "-----BEGIN RSA PRIVATE KEY-----\n"
            + "MIIEpAIBAAKCAQEA0123456789abcdefghijklmnopqrstuvwxyzAA\n"
            + "-----END RSA PRIVATE KEY-----";

    @Test
    void runFieldSecretStraddlingTheCapBoundaryIsFullyRedacted() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        User user = user();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.FAILED)
                .currentNodeId(null).flowCanonicalName("flow-A")
                // The PEM starts 20 chars before the 1000-char RUN-field cap: capping first
                // would cut the END fence off and leak the head of the key.
                .errorMessage("x".repeat(980) + PEM_KEY)
                .createdAt(Instant.now()).build();
        Project project = Project.builder().id(projectId).name("P").status(ProjectStatus.ACTIVE).build();

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));

        String composed = builder.build(List.of(), runContext(runId), user);

        assertFalse(composed.contains("BEGIN RSA PRIV"), "a key cut by the cap must not leak its head: " + composed);
        assertTrue(composed.contains("REDACTED"), "the straddling key must be replaced before the cap: " + composed);
        assertWellFormedFences(composed);
    }

    @Test
    void nodeFieldSecretsStraddlingTheCapBoundaryAreFullyRedacted() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        User user = user();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.FAILED)
                .currentNodeId(null).flowCanonicalName("flow-A")
                .createdAt(Instant.now()).build();
        Project project = Project.builder().id(projectId).name("P").status(ProjectStatus.ACTIVE).build();
        NodeExecutionEntity exec = NodeExecutionEntity.builder()
                .id(UUID.randomUUID()).runId(runId).nodeId("node-2").nodeKind("command")
                .attemptNo(1).status(NodeExecutionStatus.FAILED)
                .startedAt(Instant.now()).finishedAt(Instant.now())
                // Both secrets start within 20 chars of the 400-char node-field cap.
                .errorMessage("y".repeat(385) + PEM_KEY)
                .stepSummaryJson("z".repeat(385) + "sk-ant-" + "B".repeat(40))
                .build();

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));
        when(attemptViews.findRecentAttemptViews(eq(runId), anyInt()))
                .thenReturn(List.of(RuntimeViewMapper.node(exec)));

        String composed = builder.build(List.of(), runContext(runId), user);

        assertFalse(composed.contains("BEGIN RSA PRIV"), "PEM head must not survive the 400-char cap: " + composed);
        assertFalse(composed.contains("sk-ant-"), "a partially capped sk- key must not leak: " + composed);
        assertFalse(composed.contains("BBBBBBBBBB"), "key material must not leak: " + composed);
        assertTrue(composed.contains("REDACTED"), composed);
        assertWellFormedFences(composed);
    }

    @Test
    void nodeLogTailWindowStartingInsideAKeyStillRedacts() {
        assertNodeLogTailRedacts("github_pat_" + "Z".repeat(82), "ZZZZZZZZZZ");
    }

    @Test
    void nodeLogTailWindowStartingInsideAnApiKeyStillRedacts() {
        assertNodeLogTailRedacts("sk-ant-" + "C".repeat(40), "CCCCCCCCCC");
    }

    /** The 8 KiB tail window starts a few chars INSIDE the secret, so its matching prefix is cut off. */
    private void assertNodeLogTailRedacts(String secret, String leakedBodyFragment) {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID failedExecId = UUID.randomUUID();
        User user = user();
        // filler(100) + secret + filler(8150): the window [len-8192, len) opens inside the secret.
        String log = "p".repeat(100) + secret + "q".repeat(8150);

        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.FAILED)
                .currentNodeId("terminal").flowCanonicalName("flow-A")
                .createdAt(Instant.now()).build();
        Project project = Project.builder().id(projectId).name("P").status(ProjectStatus.ACTIVE).build();
        NodeExecutionEntity cmdFailed = NodeExecutionEntity.builder()
                .id(failedExecId).runId(runId).nodeId("node-2").nodeKind("command")
                .attemptNo(1).status(NodeExecutionStatus.FAILED)
                .startedAt(Instant.now()).finishedAt(Instant.now()).build();

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));
        when(attemptViews.findRecentAttemptViews(eq(runId), anyInt()))
                .thenReturn(List.of(RuntimeViewMapper.node(cmdFailed)));
        when(workspace.findNodeLog(runId, failedExecId, 0L))
                .thenReturn(new NodeLogResult(log, 0L, false));

        String composed = builder.build(List.of(), runContext(runId), user);

        assertFalse(composed.contains(leakedBodyFragment), "tail-first would leave the cut-open key visible: " + composed);
        assertTrue(composed.contains("REDACTED"), "redact must run before the tail window: " + composed);
        assertWellFormedFences(composed);
    }

    @Test
    void artifactsListInlinesArtifactPath() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        User user = user();

        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.COMPLETED)
                .currentNodeId(null).flowCanonicalName("flow-A")
                .createdAt(Instant.now()).build();
        Project project = Project.builder().id(projectId).name("P").status(ProjectStatus.ACTIVE).build();

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));
        when(readViews.findArtifactViews(runId)).thenReturn(List.of(RuntimeViewMapper.artifact(ArtifactVersionEntity.builder()
                .id(UUID.randomUUID()).runId(runId).artifactKey("report").nodeId("node-1")
                .path("reports/out.md").sizeBytes(42L).versionNo(1).createdAt(Instant.now())
                .build())));

        String composed = builder.build(List.of(), runContext(runId), user);

        assertTrue(composed.contains("ARTIFACTS_LIST"), composed);
        assertTrue(composed.contains("reports/out.md"), "artifact path must appear: " + composed);
        assertWellFormedFences(composed);
    }

    @Test
    void auditSelectionIsFailureFirstBeyondTheTailWindow() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        User user = user();

        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.FAILED)
                .currentNodeId(null).flowCanonicalName("flow-A")
                .createdAt(Instant.now()).build();
        Project project = Project.builder().id(projectId).name("P").status(ProjectStatus.ACTIVE).build();

        // 15 events newest-first: the only failure sits at the oldest end, far
        // outside a plain last-10 window.
        List<AuditEventEntity> events = new java.util.ArrayList<>();
        for (int seq = 15; seq >= 2; seq--) {
            events.add(AuditEventEntity.builder()
                    .id(UUID.randomUUID()).runId(runId).sequenceNo(seq)
                    .eventType("transition_applied").eventTime(Instant.now())
                    .actorType(ActorType.SYSTEM).actorId("noise-" + seq)
                    .build());
        }
        events.add(AuditEventEntity.builder()
                .id(UUID.randomUUID()).runId(runId).sequenceNo(1L)
                .eventType("node_execution_failed").eventTime(Instant.now())
                .actorType(ActorType.SYSTEM).actorId("system")
                .build());

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(events, null, false)));

        String composed = builder.build(List.of(), runContext(runId), user);

        assertTrue(composed.contains("failure-first"), "selection marker must appear: " + composed);
        assertTrue(composed.contains("node_execution_failed"), "failure event must survive selection: " + composed);
        assertTrue(composed.contains("noise-15"), "newest filler event must be kept: " + composed);
        assertFalse(composed.contains("noise-6"), "oldest filler events must be dropped: " + composed);
        assertWellFormedFences(composed);
    }

    @Test
    void flowNodesBlockInlinesCompactSnapshot() {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        User user = user();

        String snapshot = """
                {"canonical_name":"flow-A","coding_agent":"claude","start_node_id":"n1","failure_node_id":"n9","nodes":[
                  {"id":"n1","node_kind":"ai","model":"claude-sonnet-5","routing_type":"dynamic",
                   "instruction":"SECRET-PROSE-XYZ must not be inlined",
                   "retry_policy":{"on_errors":["ACP_TIMEOUT"]},"skill_refs":["catalog/review"]},
                  {"id":"n2","node_kind":"command","command_engine":"bash","success_exit_codes":[0,1],
                   "on_success":{"transition":"n9","max_loop_count":2},
                   "produced_artifacts":[{"path":"reports/out.md","required":true}]}]}
                """;
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(projectId).status(RunStatus.RUNNING)
                .currentNodeId(null).flowCanonicalName("flow-A")
                .flowSnapshotJson(snapshot)
                .createdAt(Instant.now()).build();
        Project project = Project.builder().id(projectId).name("P").status(ProjectStatus.ACTIVE).build();

        when(authorizationService.requireRunViewSnapshot(runId, user)).thenAnswer(invocation -> RuntimeViewMapper.run(run));
        when(projectAccess.requireProjectView(projectId, user)).thenReturn(project);
        when(readViews.findCurrentGateView(any())).thenReturn(Optional.empty());
        when(readViews.findAuditPage(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(RuntimeViewMapper.auditPage(new AuditQueryResult(List.of(), null, false)));

        String composed = builder.build(List.of(), runContext(runId), user);

        assertTrue(composed.contains("FLOW_NODES"), "flow structure block must emit: " + composed);
        assertTrue(composed.contains("ACP_TIMEOUT"), composed);
        assertTrue(composed.contains("on_success"), composed);
        assertTrue(composed.contains("reports/out.md"), composed);
        assertTrue(composed.contains("bash"), composed);
        assertFalse(composed.contains("SECRET-PROSE-XYZ"), "prose fields must be dropped");
        assertWellFormedFences(composed);
    }

    // -------------------- history re-feed: per-message cap, total cap, redaction --------------------

    /** A context with no entity_ids: no run/project authorization, no page_data. */
    private static ChatContext noRunContext(String message) {
        return new ChatContext(message,
                new ChatContext.UiContext(AssistantScreen.OVERVIEW, "/overview", "view", null), List.of());
    }

    @Test
    void appendHistoryTotalCapDropsOldestAndKeepsRecent() {
        User user = user();
        // 20 messages of ~5 KiB each (~100 KiB) >> HISTORY_TOTAL_MAX_CHARS (32 KiB).
        List<AssistantChatMessageEntity> history = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            history.add(AssistantChatMessageEntity.builder()
                    .id(UUID.randomUUID()).conversationId(UUID.randomUUID())
                    .role(i % 2 == 0 ? "user" : "agent")
                    .content("msg-" + i + "-marker " + "x".repeat(5000))
                    .createdAt(Instant.now()).build());
        }
        String composed = builder.build(history, noRunContext("status?"), user);

        assertTrue(composed.contains("…[older messages truncated]"), composed);
        // most recent message survives...
        assertTrue(composed.contains("msg-19-marker"), composed);
        // ...the oldest is dropped.
        assertFalse(composed.contains("msg-0-marker"), composed);
    }

    @Test
    void appendHistoryPerMessageCapTruncatesOversizedMessage() {
        User user = user();
        String big = "start-marker " + "y".repeat(6000) + " end-marker"; // > 4 KiB per-message cap
        List<AssistantChatMessageEntity> history = List.of(AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID()).conversationId(UUID.randomUUID())
                .role("user").content(big).createdAt(Instant.now()).build());
        String composed = builder.build(history, noRunContext("hi"), user);

        assertTrue(composed.contains("start-marker"), composed);
        assertTrue(composed.contains("…[truncated]"), composed);
        assertFalse(composed.contains("end-marker"), composed);
    }

    @Test
    void userMessageIsRedactedBeforeInlining() {
        User user = user();
        ChatContext context = noRunContext(
                "here use this key sk-ant-abcdefghijklmnopqrstuvwxyz for the agent");
        String composed = builder.build(List.of(), context, user);

        assertTrue(composed.contains("[REDACTED:api_key]"), composed);
        assertFalse(composed.contains("sk-ant-abcdef"), "user-message secret must be redacted: " + composed);
    }

    @Test
    void historySecretIsRedactedBeforeReFeed() {
        User user = user();
        List<AssistantChatMessageEntity> history = List.of(AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID()).conversationId(UUID.randomUUID())
                .role("user")
                .content("my token=sk-ant-abcdefghijklmnopqrstuvwxyz got leaked")
                .createdAt(Instant.now()).build());
        String composed = builder.build(history, noRunContext("help"), user);

        assertFalse(composed.contains("sk-ant-abcdef"), "history secret must be redacted: " + composed);
        assertTrue(composed.contains("[REDACTED:"), composed);
    }

    private static final class SimpleDedup implements ContextDedup {
        private final Set<String> seen = new HashSet<>();

        @Override
        public boolean seen(String hash) {
            return hash != null && seen.contains(hash);
        }

        @Override
        public void record(String hash, int bodyChars) {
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
                new ChatContext.UiContext(AssistantScreen.RUN_CONSOLE, "/runs/" + runId, "view", null),
                List.of(new ChatContext.EntityId("RUN", runId.toString())));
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
