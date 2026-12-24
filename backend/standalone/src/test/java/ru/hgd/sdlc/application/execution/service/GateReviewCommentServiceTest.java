package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewReplyCommand;
import ru.hgd.sdlc.application.execution.result.VisualReviewContext;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand.SelectionRange;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.domain.auth.*;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.*;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

@SpringBootTest(classes = HgdSdlcApplication.class)
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class GateReviewCommentServiceTest extends RuntimeIntegrationTestBase {
    @Autowired GateReviewCommentService service;
    @Autowired GateReviewCycleRepository cycles;
    @Autowired GateReviewSlotRepository slots;
    @SpyBean GateReviewCommentRepository comments;
    @SpyBean ObjectMapper receiptMapper;
    @Autowired RunRepositoryRepository repositories;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired IdempotencyRepository receipts;
    @Autowired GitReviewService gitReview;
    @Autowired RunCodeEditService codeEdits;
    @Autowired ExecutionArtifactVersionRepository artifacts;
    private GateInstanceEntity gate;
    private RunEntity run;
    private User assignee;
    private User reviewer;
    private UUID teamId;
    private String sha;
    private String otherSha;

    @BeforeEach
    void setup() throws Exception {
        reset(comments);
        resetRuntimeData();
        configureRuntime(tempDir, null);
        teamId = createTeam("comments").getId();
        var project = createProject("file:///unused", teamId);
        assignee = actor(TeamRole.DEV);
        reviewer = actor(TeamRole.QA);
        String marker = "{\"human_approval_contract\":\"role_review_v1\"}";
        run = persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(project.getId())
                .targetBranch("main").flowCanonicalName("comments@1.0")
                .flowSnapshotJson("{\"nodes\":[{\"id\":\"approval\",\"node_kind\":\"human_approval\","
                        + "\"assignee\":\"DEV\",\"reviewers\":[\"QA\",\"SA\"]}]}")
                .launchParamsJson(marker).status(RunStatus.WAITING_GATE).currentNodeId("approval")
                .featureRequest("review").workspaceRoot(tempDir.toString()).createdBy("test")
                .createdAt(Instant.now()).build());
        gate = gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(UUID.randomUUID()).nodeId("approval").gateKind(GateKind.HUMAN_APPROVAL)
                .assigneeRole("DEV").status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson(marker).openedAt(Instant.now()).build());
        sha = initRepository("main", "base main");
        otherSha = initRepository("frontend", "base frontend");
    }

    @Test
    void savesConfirmedVisualRequestAsFeedbackAndLeavesSourceIntact() throws Exception {
        persistVisualGateAttempt();
        Path source = Path.of(run.getWorkspaceRoot()).resolve("main/index.html");
        String html = "<button data-design-id='send'>Submit</button>";
        Files.writeString(source, html);
        var base = visualCommand(html, "send", null, "Submit", null, "main", "index.html");
        var anchor = base.visualContext();
        var operation = new VisualReviewContext.Operation("replace_text", null, "Submit", "Apply", null);
        var request = new CreateGateReviewCommentCommand(null, null, "main", "index.html", "HEAD", sha, sha,
                null, null, "Apply", UUID.randomUUID(), null, null, new VisualReviewContext(null, anchor.fileSha256(),
                "send", anchor.point(), anchor.viewport(), anchor.quote(), null, null, operation, null));
        String signature = service.confirmContext(gate.getId(), request, assignee);
        var saved = service.create(gate.getId(), visualWithSignature(request, signature), assignee);
        assertEquals(operation.instruction(), saved.getBody());
        assertEquals(operation, objectMapper.readValue(saved.getVisualContextJson(), VisualReviewContext.class).operation());
        assertEquals(html, Files.readString(source));
    }

    @Test
    void projectVisualCommentRejectsStaleSourceAndPreservesHistoryAndReplay() throws Exception {
        persistVisualGateAttempt();
        Path source = Path.of(run.getWorkspaceRoot()).resolve("main/index.html");
        String html = "<body><main><h1 data-design-id='title'>Hello</h1></main></body>";
        Files.writeString(source, html);
        var first = visualCommand(html, "title", null, "Hello", null, "main", "index.html");
        String signature = service.confirmContext(gate.getId(), first, assignee);
        var command = visualWithSignature(first, signature);
        Files.writeString(source, html.replace("Hello", "Changed"));
        assertThrows(ConflictException.class, () -> service.create(gate.getId(), command, assignee));
        Files.writeString(source, html);
        var saved = service.create(gate.getId(), command, assignee);
        assertEquals("VISUAL", saved.getContextType());
        assertEquals("main", saved.getRepositoryAlias());
        assertEquals("index.html", saved.getFilePath());
        assertNull(saved.getArtifactPath());
        assertNull(saved.getStartLine());
        assertEquals("Hello", objectMapper.readTree(saved.getVisualContextJson()).path("quote").asText());
        assertEquals(ChecksumUtil.sha256(html), objectMapper.readTree(saved.getVisualContextJson()).path("file_sha256").asText());
        service.reply(gate.getId(), saved.getId(), new CreateGateReviewReplyCommand("reply", UUID.randomUUID()), reviewer);
        Files.delete(source);
        setPhase(GateStatus.APPROVED);
        assertEquals(saved.getId(), service.create(gate.getId(), command, assignee).getId());
        var history = service.list(gate.getId(), assignee);
        assertEquals(1, history.size());
        assertEquals(saved.getVisualContextJson(), history.getFirst().getVisualContextJson());
        assertEquals("reply", history.getFirst().getReplies().getFirst().getBody());
    }

    @Test
    void workspaceWriteAfterVisualRefreshInvalidatesProofBeforeAcceptance() throws Exception {
        persistVisualGateAttempt();
        Path source = Path.of(run.getWorkspaceRoot()).resolve("main/index.html");
        String html = "<h1 data-design-id='title'>Hello</h1>";
        String changed = html.replace("Hello", "Changed");
        Files.writeString(source, html);
        var first = visualCommand(html, "title", null, "Hello", null, "main", "index.html");
        var command = visualWithSignature(first, service.confirmContext(gate.getId(), first, assignee));
        assertThrows(ConflictException.class, () -> service.create(gate.getId(), command, assignee, () -> {
            String signature = service.confirmContext(gate.getId(), command, assignee);
            codeEdits.saveFile(run.getId(), "main/index.html", changed, ChecksumUtil.sha256(html));
            return signature;
        }));
        assertTrue(service.list(gate.getId(), assignee).isEmpty());
        codeEdits.saveFile(run.getId(), "main/index.html", html, ChecksumUtil.sha256(changed));
        var current = visualWithSignature(first, service.confirmContext(gate.getId(), first, assignee));
        assertNotNull(service.create(gate.getId(), current, assignee).getId());
    }

    @Test
    void registeredVisualArtifactUsesRawHtmlChecksumAndSavedArtifactIdentity() throws Exception {
        persistVisualGateAttempt();
        var producer = persistAttemptHistory(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("analyze").nodeKind("ai").attemptNo(1).status(NodeExecutionStatus.SUCCEEDED).startedAt(Instant.now()).build());
        String path = ".hgsdlc/nodes/analyze/attempt-1/report.htm";
        Path source = Path.of(run.getWorkspaceRoot()).resolve(path);
        Files.createDirectories(source.getParent());
        String html = "<section>Summary</section>\r\n";
        Files.writeString(source, html);
        artifacts.save(ArtifactVersionEntity.builder().id(UUID.randomUUID()).runId(run.getId()).nodeId("analyze")
                .nodeExecutionId(producer.getId()).artifactKey("report").path(source.toString()).scope(ArtifactScope.RUN)
                .kind(ArtifactKind.PRODUCED).checksum(ChecksumUtil.sha256(html)).versionNo(1).createdAt(Instant.now()).build());
        gate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        gate.setPayloadJson("{\"human_approval_contract\":\"role_review_v1\",\"run_scope_changes\":[{\"path\":\"" + path + "\",\"status\":\"added\"}]}");
        gateInstanceRepository.save(gate);
        var diff = gitReview.buildGateDiff(gate.getId(), path, null, assignee);
        var artifact = new CreateGateReviewCommentCommand.ArtifactContext(path, diff.artifactContext().contentSha256());
        assertNotEquals(ChecksumUtil.sha256(html), artifact.contentSha256());
        var initial = visualCommand(html, null, "0", "Summary", artifact, null, null);
        var command = visualWithSignature(initial, service.confirmContext(gate.getId(), initial, assignee));
        var saved = service.create(gate.getId(), command, assignee);
        assertEquals("VISUAL", saved.getContextType());
        assertEquals(path, saved.getArtifactPath());
        assertEquals(artifact.contentSha256(), saved.getArtifactContentSha256());
        assertEquals(ChecksumUtil.sha256(html), objectMapper.readTree(saved.getVisualContextJson()).path("file_sha256").asText());
        assertEquals(producer.getId(), saved.getProducerNodeExecutionId());
    }

    private void persistVisualGateAttempt() {
        persistAttemptHistory(NodeExecutionEntity.builder().id(gate.getNodeExecutionId()).runId(run.getId())
                .nodeId(gate.getNodeId()).nodeKind("human_approval").attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE).startedAt(Instant.now()).build());
    }

    private CreateGateReviewCommentCommand visualCommand(String html, String id, String path, String quote,
            CreateGateReviewCommentCommand.ArtifactContext artifact, String alias, String file) {
        var context = new VisualReviewContext(null, ChecksumUtil.sha256(html), id,
                new VisualReviewContext.Point(0.3, 0.6), new VisualReviewContext.Viewport(1440, 900), quote,
                null, null, null, path);
        return new CreateGateReviewCommentCommand(null, null, alias, file, alias == null ? null : "HEAD",
                alias == null ? null : sha, alias == null ? null : sha, null, null, "visual feedback", UUID.randomUUID(),
                artifact, null, context);
    }

    private CreateGateReviewCommentCommand visualWithSignature(CreateGateReviewCommentCommand command, String signature) {
        return new CreateGateReviewCommentCommand(command.expectedSlotVersion(), command.reviewerRole(),
                command.repositoryAlias(), command.filePath(), command.diffSide(), command.baseSha(), command.headSha(),
                command.range(), command.selectedText(), command.body(), command.clientRequestId(), command.artifactContext(),
                signature, command.visualContext());
    }

    @Test
    void runSourceReturnsRevisionOfNormalizedDisplayedTextWithoutGitMetadata() throws Exception {
        String path = ".hgsdlc/nodes/analyze/attempt-1/report.md";
        gate.setPayloadJson("{\"human_approval_contract\":\"role_review_v1\",\"run_scope_changes\":[{\"path\":\"" + path + "\",\"status\":\"added\"}]}");
        gateInstanceRepository.save(gate);
        Path source = Path.of(run.getWorkspaceRoot()).resolve(path);
        Files.createDirectories(source.getParent());
        Files.writeString(source, "\ufeffReport\r\n😀 text\r");
        var diff = gitReview.buildGateDiff(gate.getId(), path, null, assignee);
        assertEquals("Report\n😀 text\n", diff.modifiedContent());
        assertNull(diff.repositoryAlias());
        assertNull(diff.baseSha());
        var json = objectMapper.valueToTree(diff);
        assertEquals(path, json.path("artifactContext").path("workspacePath").asText());
        assertEquals("8a5a78067c7e13c8305fcafdbe9e2a9a1e6669812811183ac6119ff885c2ccb8", json.path("artifactContext").path("contentSha256").asText());
    }

    @Test
    void artifactCommentValidatesRevisionAndSelectionAndSurvivesFileRemovalAndClosure() throws Exception {
        String path = ".hgsdlc/nodes/analyze/attempt-1/report.md";
        gate.setPayloadJson("{\"human_approval_contract\":\"role_review_v1\",\"run_scope_changes\":[{\"path\":\"" + path + "\",\"status\":\"added\"}]}");
        gateInstanceRepository.save(gate);
        Path source = Path.of(run.getWorkspaceRoot()).resolve(path);
        Files.createDirectories(source.getParent());
        Files.writeString(source, "Report\n😀 text\n");
        var diff = gitReview.buildGateDiff(gate.getId(), path, null, assignee);
        String sha256 = objectMapper.valueToTree(diff).path("artifactContext").path("contentSha256").asText();
        var commandJson = objectMapper.createObjectNode();
        commandJson.putObject("artifactContext").put("workspacePath", path).put("contentSha256", sha256);
        commandJson.putObject("range").put("startLine", 2).put("startColumn", 1).put("endLine", 2).put("endColumn", 3);
        commandJson.put("selectedText", "😀").put("body", "fix unicode").put("clientRequestId", UUID.randomUUID().toString());
        var command = confirm(gate.getId(), objectMapper.treeToValue(commandJson, CreateGateReviewCommentCommand.class), assignee);
        var saved = service.create(gate.getId(), command, assignee);
        assertEquals("RUN_ARTIFACT", objectMapper.valueToTree(saved).path("contextType").asText());
        assertEquals(2, saved.getStartLine());
        assertNull(saved.getRepositoryAlias());
        var reply = service.reply(gate.getId(), saved.getId(), new CreateGateReviewReplyCommand("reply", UUID.randomUUID()), reviewer);
        assertNotNull(reply.getId());
        Files.delete(source);
        setPhase(GateStatus.APPROVED);
        assertEquals(saved.getId(), service.create(gate.getId(), command, assignee).getId());
        var history = service.list(gate.getId(), assignee);
        assertEquals("😀", history.getFirst().getSelectedText());
        assertEquals("reply", history.getFirst().getReplies().getFirst().getBody());
    }

    @Test
    void currentInputArtifactCanBeDiscussedWithoutSnapshotOrApprovalCycleIncludingFailedValidation() throws Exception {
        String path = ".hgsdlc/nodes/approval/attempt-1/input.md";
        run.setFlowSnapshotJson("{\"nodes\":[{\"id\":\"approval\",\"node_kind\":\"human_input\",\"allowed_roles\":[\"DEV\"]}]}");
        runRepository.save(run);
        gate.setGateKind(GateKind.HUMAN_INPUT);
        gate.setStatus(GateStatus.AWAITING_INPUT);
        gate.setPayloadJson("{\"human_input_artifacts\":[{\"workspace_path\":\"" + path + "\"}]}");
        gateInstanceRepository.save(gate);
        Files.createDirectories(Path.of(run.getWorkspaceRoot()).resolve(path).getParent());
        Files.writeString(Path.of(run.getWorkspaceRoot()).resolve(path), "server input");
        var source = gitReview.buildGateDiff(gate.getId(), path, null, assignee);
        assertEquals(path, source.artifactContext().workspacePath());
        var command = confirm(gate.getId(), artifactCommand(path, "server input", "server", new SelectionRange(1,1,1,7), UUID.randomUUID()), assignee);
        var root = service.create(gate.getId(), command, assignee);
        assertNull(root.getReviewCycleId());
        assertTrue(cycles.findByGateId(gate.getId()).isEmpty());
        setPhase(GateStatus.FAILED_VALIDATION);
        assertNotNull(service.reply(gate.getId(), root.getId(), new CreateGateReviewReplyCommand("validation reply", UUID.randomUUID()), assignee));
        assertThrows(ForbiddenException.class, () -> service.create(gate.getId(), artifactCommand(path, "server input", "server", new SelectionRange(1,1,1,7), UUID.randomUUID()), reviewer));
        setPhase(GateStatus.SUBMITTED);
        assertThrows(ConflictException.class, () -> service.reply(gate.getId(), root.getId(), new CreateGateReviewReplyCommand("late", UUID.randomUUID()), assignee));
        assertEquals(root.getId(), service.create(gate.getId(), command, assignee).getId());
        Files.delete(Path.of(run.getWorkspaceRoot()).resolve(path));
        assertEquals("server", service.list(gate.getId(), assignee).getFirst().getSelectedText());
    }

    @Test
    void explicitOlderSourceOnNewGateCreatesNewRootWithoutMovingOriginalHistory() throws Exception {
        String path = ".hgsdlc/nodes/analyze/attempt-1/report.md";
        exposeRunSource(path, "text");
        var command = confirm(gate.getId(), artifactCommand(path, "text", "text", new SelectionRange(1,1,1,5), UUID.randomUUID()), assignee);
        var old = service.create(gate.getId(), command, assignee);
        setPhase(GateStatus.REWORK_REQUESTED);
        var next = gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(UUID.randomUUID()).nodeId("approval").gateKind(GateKind.HUMAN_APPROVAL)
                .assigneeRole("DEV").status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson(gate.getPayloadJson()).openedAt(Instant.now()).build());
        var fresh = service.create(next.getId(), confirm(next.getId(), command, assignee), assignee);
        assertNotEquals(old.getId(), fresh.getId());
        assertEquals(next.getId(), fresh.getGateId());
        assertEquals(path, fresh.getArtifactPath());
        assertEquals(List.of(old.getId()), service.list(gate.getId(), assignee).stream().map(GateReviewCommentEntity::getId).toList());
        assertEquals(List.of(fresh.getId()), service.list(next.getId(), assignee).stream().map(GateReviewCommentEntity::getId).toList());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void currentCodeAndGeneralReceiptFingerprintsAndHistoricalResponseShapesRemainReplayable(boolean code) throws Exception {
        UUID request = UUID.fromString("00000000-0000-0000-0000-000000000011");
        var command = code
                ? confirm(gate.getId(), command(null, null, request, "HEAD", "main", "legacy"), assignee)
                : new CreateGateReviewCommentCommand(null, null, null, null, null, null, null, null, null, "legacy", request);
        var original = service.create(gate.getId(), command, assignee);
        var receipt = receipts.findByIdempotencyKeyAndScope(request.toString(), "owned_gate_comment:" + gate.getId() + ":" + assignee.getId()).orElseThrow();
        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put("gate_id", gate.getId());
        payload.put("message", command.receiptPayload());
        String expectedHash = ru.hgd.sdlc.domain.shared.util.ChecksumUtil.sha256(objectMapper.writeValueAsString(payload));
        assertEquals(expectedHash, receipt.getRequestHash());
        receipt.setRequestHash(ru.hgd.sdlc.domain.shared.util.ChecksumUtil.sha256(objectMapper.writeValueAsString(payload.reversed())));
        var oldResponse = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(receipt.getResponseJson());
        oldResponse.remove(List.of("contextType", "artifactPath", "artifactContentSha256", "producerNodeId", "producerNodeExecutionId", "producerAttemptNo"));
        receipt.setResponseJson(objectMapper.writeValueAsString(oldResponse));
        receipts.saveAndFlush(receipt);
        setPhase(GateStatus.APPROVED);
        var replay = service.create(gate.getId(), command, assignee);
        assertEquals(original.getId(), replay.getId());
        assertEquals(code ? "CODE" : "GENERAL", objectMapper.valueToTree(replay).path("contextType").asText());
    }

    @Test
    void artifactNewWritesRejectStaleInvisibleMalformedAndUnmatchedSource() throws Exception {
        String path = ".hgsdlc/nodes/analyze/attempt-1/report.md";
        exposeRunSource(path, "first\n😀 text\n");
        var command = artifactCommand(path, "first\n😀 text\n", "first", new SelectionRange(1, 1, 1, 6), UUID.randomUUID());
        Files.writeString(Path.of(run.getWorkspaceRoot()).resolve(path), "other\n😀 text\n");
        assertTrue(assertThrows(ConflictException.class, () -> service.confirmContext(gate.getId(), command, assignee))
                .getMessage().startsWith("STALE_ARTIFACT_SOURCE"));
        var badSnippet = artifactCommand(path, "other\n😀 text\n", "first", new SelectionRange(1, 1, 1, 6), UUID.randomUUID());
        assertThrows(ValidationException.class, () -> service.confirmContext(gate.getId(), badSnippet, assignee));
        for (String invalid : List.of(".hgsdlc/../main/secret", ".hgsdlc/nodes//file", ".hgsdlc/nodes/./file", ".hgsdlc/a\\b", " .hgsdlc/a")) {
            assertThrows(ValidationException.class, () -> service.confirmContext(gate.getId(), artifactCommand(invalid, "text", "text", new SelectionRange(1, 1, 1, 5), UUID.randomUUID()), assignee));
        }
        assertThrows(NotFoundException.class, () -> service.confirmContext(gate.getId(), artifactCommand(".hgsdlc/invisible.md", "text", "text", new SelectionRange(1, 1, 1, 5), UUID.randomUUID()), assignee));
        var mixed = new CreateGateReviewCommentCommand(null, null, "main", "src/main.ts", "HEAD", sha, sha,
                new SelectionRange(1, 1, 1, 6), "other", "mixed", UUID.randomUUID(), command.artifactContext());
        assertThrows(ValidationException.class, () -> service.confirmContext(gate.getId(), mixed, assignee));
        assertTrue(service.list(gate.getId(), assignee).isEmpty());
    }

    @Test
    void artifactBinaryOversizedDeletedAndSymlinkSourcesCannotCreateNewRoots() throws Exception {
        String path = ".hgsdlc/nodes/analyze/attempt-1/report.md";
        exposeRunSource(path, "text");
        var command = artifactCommand(path, "text", "text", new SelectionRange(1, 1, 1, 5), UUID.randomUUID());
        Files.write(Path.of(run.getWorkspaceRoot()).resolve(path), new byte[]{0, 1, 2});
        assertNull(gitReview.buildGateDiff(gate.getId(), path, null, assignee).artifactContext());
        assertThrows(ValidationException.class, () -> service.confirmContext(gate.getId(), command, assignee));
        Files.writeString(Path.of(run.getWorkspaceRoot()).resolve(path), "a".repeat(512_001));
        assertTrue(gitReview.buildGateDiff(gate.getId(), path, null, assignee).tooLarge());
        assertThrows(ValidationException.class, () -> service.confirmContext(gate.getId(), command, assignee));
        Files.delete(Path.of(run.getWorkspaceRoot()).resolve(path));
        assertThrows(NotFoundException.class, () -> service.confirmContext(gate.getId(), command, assignee));
        Path outside = Files.createTempFile("outside-source", ".md");
        try {
            Files.writeString(outside, "text");
            Files.createSymbolicLink(Path.of(run.getWorkspaceRoot()).resolve(path), outside);
            assertThrows(ValidationException.class, () -> service.confirmContext(gate.getId(), command, assignee));
        } finally { Files.deleteIfExists(outside); }
        assertTrue(service.list(gate.getId(), assignee).isEmpty());
    }

    @Test
    void concurrentArtifactRetriesCreateOneRootAndChangedPayloadConflicts() throws Exception {
        String path = ".hgsdlc/nodes/analyze/attempt-1/report.md";
        exposeRunSource(path, "text");
        var command = confirm(gate.getId(), artifactCommand(path, "text", "text", new SelectionRange(1, 1, 1, 5), UUID.randomUUID()), assignee);
        try (var executor = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            var actions = List.of(1, 2).stream().map(index -> executor.submit(() -> {
                ready.countDown(); assertTrue(start.await(10, TimeUnit.SECONDS));
                return service.create(gate.getId(), command, assignee).getId();
            })).toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS)); start.countDown();
            assertEquals(actions.getFirst().get(20, TimeUnit.SECONDS), actions.getLast().get(20, TimeUnit.SECONDS));
        }
        var changed = new CreateGateReviewCommentCommand(null, null, null, null, null, null, null,
                command.range(), command.selectedText(), "changed body", command.clientRequestId(), command.artifactContext());
        assertThrows(ConflictException.class, () -> service.create(gate.getId(), changed, assignee));
        for (var changedContext : List.of(
                new CreateGateReviewCommentCommand.ArtifactContext(".hgsdlc/other.md", command.artifactContext().contentSha256()),
                new CreateGateReviewCommentCommand.ArtifactContext(path, "0".repeat(64)))) {
            var changedSource = new CreateGateReviewCommentCommand(null, null, null, null, null, null, null,
                    command.range(), command.selectedText(), command.body(), command.clientRequestId(), changedContext);
            assertThrows(ConflictException.class, () -> service.create(gate.getId(), changedSource, assignee));
        }
        var changedRange = new CreateGateReviewCommentCommand(null, null, null, null, null, null, null,
                new SelectionRange(1,1,1,4), "tex", command.body(), command.clientRequestId(), command.artifactContext());
        assertThrows(ConflictException.class, () -> service.create(gate.getId(), changedRange, assignee));
        assertEquals(1, service.list(gate.getId(), assignee).size());
        assignee.setEnabled(false);
        assertThrows(ForbiddenException.class, () -> service.create(gate.getId(), command, assignee));
    }

    private void exposeRunSource(String path, String text) throws Exception {
        gate.setPayloadJson("{\"human_approval_contract\":\"role_review_v1\",\"run_scope_changes\":[{\"path\":\"" + path + "\",\"status\":\"added\"}]}");
        gateInstanceRepository.save(gate);
        Files.createDirectories(Path.of(run.getWorkspaceRoot()).resolve(path).getParent());
        Files.writeString(Path.of(run.getWorkspaceRoot()).resolve(path), text);
    }

    private CreateGateReviewCommentCommand artifactCommand(String path, String source, String selected,
            SelectionRange range, UUID requestId) {
        return new CreateGateReviewCommentCommand(null, null, null, null, null, null, null, range, selected, "artifact feedback", requestId,
                new CreateGateReviewCommentCommand.ArtifactContext(path, ru.hgd.sdlc.domain.shared.util.ChecksumUtil.sha256(source)));
    }

    @ParameterizedTest
    @EnumSource(value = GateStatus.class, names = {"AWAITING_ASSIGNEE_DECISION", "REVIEW_IN_PROGRESS", "AWAITING_FINAL_ASSIGNEE_DECISION"})
    void assigneeAndOperatorCommentInEveryOpenPhaseWithoutChangingGateOrCycle(GateStatus phase) {
        var cycle = phase == GateStatus.AWAITING_ASSIGNEE_DECISION ? null : startReview();
        setPhase(phase);
        var command = confirm(gate.getId(), command(null, null, UUID.randomUUID(), "HEAD", "main", "main feedback"), assignee);
        var operator = User.builder().id(UUID.randomUUID()).username("operator").globalRole(GlobalRole.ADMIN).enabled(true).build();
        var operatorCommand = confirm(gate.getId(), command(null, null, UUID.randomUUID(), "BASE", "main", "operator feedback"), operator);
        long version = gateInstanceRepository.findById(gate.getId()).orElseThrow().getResourceVersion();
        var saved = service.create(gate.getId(), command, assignee);
        assertEquals(assignee.getId(), saved.getAuthorUserId());
        assertEquals(assignee.getUsername(), saved.getAuthorUsername());
        assertEquals("DEV", saved.getAuthorRole());
        assertNotNull(saved.getCreatedAt());
        assertEquals(cycle == null ? null : cycle.getId(), saved.getReviewCycleId());
        assertEquals("ADMIN", service.create(gate.getId(), operatorCommand, operator).getAuthorRole());
        assertEquals(version, gateInstanceRepository.findById(gate.getId()).orElseThrow().getResourceVersion());
        if (cycle != null) {
            assertEquals(0, cycles.findByGateId(gate.getId()).orElseThrow().getResourceVersion());
            assertTrue(slots.findByCycleId(cycle.getId()).stream().allMatch(slot -> slot.getStatus() == GateReviewSlotStatus.PENDING));
        }
    }

    @Test
    void discussionNeverClaimsSlotsAndRemainsAvailableAfterPersonalVerdict() {
        var cycle = startReview();
        var first = service.create(gate.getId(), confirm(gate.getId(), command(TeamRole.QA, 999L, UUID.randomUUID(), "BASE", "main", "first"), reviewer), reviewer);
        assertEquals(cycle.getId(), first.getReviewCycleId());
        assertNull(slot(TeamRole.QA).getReviewerUserId());
        assertEquals(0, slot(TeamRole.QA).getResourceVersion());
        var owned = slot(TeamRole.QA);
        owned.setReviewerUserId(reviewer.getId());
        owned.setReviewerUsername(reviewer.getUsername());
        owned.setStatus(GateReviewSlotStatus.APPROVED);
        owned.setDecidedAt(Instant.now());
        slots.save(owned);
        reviewer.setUsername("renamed");
        reviewer.setTeamRole(TeamRole.TEAM_MEMBER);
        var second = service.create(gate.getId(), confirm(gate.getId(), command(null, null, UUID.randomUUID(), "HEAD", "main", "after verdict"), reviewer), reviewer);
        assertEquals("TEAM_MEMBER", second.getAuthorRole());
        assertEquals("renamed", second.getAuthorUsername());
        assertEquals(2, service.list(gate.getId(), reviewer).size());
        assertEquals(GateReviewSlotStatus.APPROVED, slot(TeamRole.QA).getStatus());
    }

    @Test
    void configuredRolesAndOperatorsDiscussRegardlessOfRequestedRoleOrOtherOwner() {
        startReview();
        var command = command(TeamRole.QA, 0L, UUID.randomUUID(), "HEAD", "main", "feedback");
        var sa = actor(TeamRole.SA);
        assertNotNull(service.create(gate.getId(), confirm(gate.getId(), command, sa), sa));
        var foreign = actor(TeamRole.QA);
        foreign.setTeamId(createTeam("foreign").getId());
        assertThrows(ForbiddenException.class, () -> service.create(gate.getId(), command, foreign));
        var operator = User.builder().id(UUID.randomUUID()).username("admin").globalRole(GlobalRole.ADMIN).enabled(true).build();
        assertNotNull(service.create(gate.getId(), confirm(gate.getId(), command(null, 123L, UUID.randomUUID(), "HEAD", "main", "operator"), operator), operator));
        var reviewerCommand = confirm(gate.getId(), command, reviewer);
        assertNotNull(service.create(gate.getId(), reviewerCommand, reviewer));
        var other = actor(TeamRole.QA);
        assertNotNull(service.create(gate.getId(), confirm(gate.getId(), command(TeamRole.QA, 1L, UUID.randomUUID(), "HEAD", "main", "other"), other), other));
        assertThrows(ForbiddenException.class, () -> service.create(gate.getId(), command, actor(TeamRole.TEAM_MEMBER)));
        reviewer.setEnabled(false);
        assertThrows(ForbiddenException.class, () -> service.create(gate.getId(), reviewerCommand, reviewer));
    }

    @Test
    void closedGateRejectsNewDiscussionButReplaysCompletedRequestWithCurrentAccess() {
        startReview();
        var command = confirm(gate.getId(), command(TeamRole.QA, 0L, UUID.randomUUID(), "HEAD", "main", "first"), reviewer);
        var first = service.create(gate.getId(), command, reviewer);
        assertThrows(ConflictException.class, () -> service.create(gate.getId(), command(TeamRole.QA, 2L, command.clientRequestId(), "HEAD", "main", "first"), reviewer));
        setPhase(GateStatus.APPROVED);
        assertEquals(first.getId(), service.create(gate.getId(), command, reviewer).getId());
        assertThrows(ConflictException.class, () -> service.create(gate.getId(), command(null, null, UUID.randomUUID(), "HEAD", "main", "late"), assignee));
        reviewer.setEnabled(false);
        assertThrows(ForbiddenException.class, () -> service.create(gate.getId(), command, reviewer));
        reviewer.setEnabled(true);
        reviewer.setTeamId(createTeam("transferred").getId());
        assertThrows(ForbiddenException.class, () -> service.create(gate.getId(), command, reviewer));
    }

    @Test
    void completedCommentReplaysAfterRoleChangeButNewDiscussionRequiresConfiguredRole() {
        var command = confirm(gate.getId(), command(null, null, UUID.randomUUID(), "HEAD", "main", "saved"), reviewer);
        var first = service.create(gate.getId(), command, reviewer);
        reviewer.setTeamRole(TeamRole.TEAM_MEMBER);
        assertEquals(first.getId(), service.create(gate.getId(), command, reviewer).getId());
        assertThrows(ForbiddenException.class, () -> service.create(gate.getId(),
                command(null, null, UUID.randomUUID(), "HEAD", "main", "new"), reviewer));
    }

    @Test
    void repliesUseSavedRootWithoutWorkspaceAndNeverClaimSlotsEvenAfterVerdict() throws Exception {
        var root = service.create(gate.getId(), confirm(gate.getId(), command(null, null, UUID.randomUUID(), "HEAD", "main", "saved root"), reviewer), reviewer);
        try (var paths = Files.walk(Path.of(run.getWorkspaceRoot()).resolve("main"))) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
        }
        var request = new CreateGateReviewReplyCommand("reply without workspace", UUID.randomUUID());
        var first = service.reply(gate.getId(), root.getId(), request, reviewer);
        startReview();
        assertNull(slot(TeamRole.QA).getReviewerUserId());
        var owned = slot(TeamRole.QA);
        owned.setReviewerUserId(reviewer.getId()); owned.setStatus(GateReviewSlotStatus.APPROVED);
        owned.setReviewerUsername(reviewer.getUsername()); owned.setDecidedAt(Instant.now()); slots.save(owned);
        var second = service.reply(gate.getId(), root.getId(), new CreateGateReviewReplyCommand("after verdict", UUID.randomUUID()), reviewer);
        assertEquals(List.of(first.getId(), second.getId()), service.list(gate.getId(), reviewer).getFirst()
                .getReplies().stream().map(GateReviewReplyEntity::getId).toList());
        assertEquals(GateReviewSlotStatus.APPROVED, slot(TeamRole.QA).getStatus());
        assertEquals(1, slot(TeamRole.QA).getResourceVersion());
        reviewer.setTeamRole(TeamRole.TEAM_MEMBER);
        assertEquals(first.getId(), service.reply(gate.getId(), root.getId(), request, reviewer).getId());
        reviewer.setEnabled(false);
        assertThrows(ForbiddenException.class, () -> service.reply(gate.getId(), root.getId(), request, reviewer));
    }

    @Test
    void replyFailureRollsBackMessageAndReceipt() {
        var root = service.create(gate.getId(), confirm(gate.getId(), command(null, null, UUID.randomUUID(), "HEAD", "main", "root"), assignee), assignee);
        var request = new CreateGateReviewReplyCommand("reply", UUID.randomUUID());
        doThrow(new IllegalStateException("reply insert failure")).when(comments).saveReply(any());
        assertThrows(IllegalStateException.class, () -> service.reply(gate.getId(), root.getId(), request, reviewer));
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class));
        assertTrue(service.list(gate.getId(), reviewer).getFirst().getReplies().isEmpty());
        reset(comments);
        assertNotNull(service.reply(gate.getId(), root.getId(), request, reviewer).getId());
    }

    @Test
    void absentGateAndAbsentRunStayNotFoundWhileKnownForeignGateMutationIsForbidden() {
        var command = command(null, null, UUID.randomUUID(), "HEAD", "main", "feedback");
        assertThrows(NotFoundException.class, () -> service.create(UUID.randomUUID(), command, assignee));
        var foreign = actor(TeamRole.DEV);
        foreign.setTeamId(createTeam("foreign-read").getId());
        assertThrows(ForbiddenException.class, () -> service.create(gate.getId(), command, foreign));
        assertThrows(NotFoundException.class, () -> service.list(gate.getId(), foreign));
        repositories.deleteByRunIdIn(List.of(run.getId()));
        runRepository.deleteByIdIn(List.of(run.getId()));
        assertThrows(NotFoundException.class, () -> service.create(gate.getId(), command, assignee));
    }

    @Test
    void insertFailureRollsBackClaimAndReceipt() {
        startReview();
        var command = confirm(gate.getId(), command(TeamRole.QA, 0L, UUID.randomUUID(), "HEAD", "main", "first"), reviewer);
        doThrow(new IllegalStateException("insert failure")).when(comments).save(any());
        assertThrows(IllegalStateException.class, () -> service.create(gate.getId(), command, reviewer));
        assertEquals(GateReviewSlotStatus.PENDING, slot(TeamRole.QA).getStatus());
        assertNull(slot(TeamRole.QA).getReviewerUserId());
        assertEquals(0, slot(TeamRole.QA).getResourceVersion());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class));
        reset(comments);
        assertNotNull(service.create(gate.getId(), command, reviewer).getId());
    }

    @Test
    void responseSerializationFailureRollsBackCommentAndMarker() throws Exception {
        startReview();
        var command = confirm(gate.getId(), command(TeamRole.QA, 0L, UUID.randomUUID(), "HEAD", "main", "feedback"), reviewer);
        doThrow(new JsonProcessingException("response failure") {}).when(receiptMapper).writeValueAsString(
                org.mockito.ArgumentMatchers.isA(GateReviewCommentEntity.class));
        try {
            assertThrows(ValidationException.class, () -> service.create(gate.getId(), command, reviewer));
            assertEquals(GateReviewSlotStatus.PENDING, slot(TeamRole.QA).getStatus());
            assertTrue(service.list(gate.getId(), assignee).isEmpty());
            assertEquals(0, jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class));
        } finally {
            reset(receiptMapper);
        }
        assertNotNull(service.create(gate.getId(), command, reviewer));
    }

    @Test
    void invalidContextDoesNotClaimSlotAndActualShaMustBelongToSelectedRepository() {
        startReview();
        var valid = command(TeamRole.QA, 0L, UUID.randomUUID(), "HEAD", "main", "feedback");
        for (var invalid : List.of(
                command(TeamRole.QA, 0L, UUID.randomUUID(), "UNKNOWN", "main", "feedback"),
                command(TeamRole.QA, 0L, UUID.randomUUID(), "HEAD", "absent", "feedback"),
                replace(valid, "../secret", sha, new SelectionRange(1, 1, 1, 3), "x"),
                replace(valid, "/absolute", sha, new SelectionRange(1, 1, 1, 3), "x"),
                replace(valid, "C:\\secret", sha, new SelectionRange(1, 1, 1, 3), "x"),
                replace(valid, "src/main.ts", "HEAD", new SelectionRange(1, 1, 1, 3), "x"),
                replace(valid, "src/main.ts", otherSha, new SelectionRange(1, 1, 1, 3), "x"),
                replace(valid, "src/main.ts", sha, new SelectionRange(0, 1, 1, 3), "x"),
                replace(valid, "src/main.ts", sha, new SelectionRange(2, 2, 1, 3), "x"),
                replace(valid, "src/main.ts", sha, new SelectionRange(1, 3, 1, 2), "x"),
                replace(valid, "src/main.ts", sha, new SelectionRange(1, 1, 1, 3), "")
        )) {
            assertThrows(ValidationException.class, () -> service.confirmContext(gate.getId(), invalid, reviewer), invalid.toString());
        }
        var blank = confirm(gate.getId(), command(TeamRole.QA, 0L, UUID.randomUUID(), "HEAD", "main", "  "), reviewer);
        assertThrows(ValidationException.class, () -> service.create(gate.getId(), blank, reviewer));
        assertNull(slot(TeamRole.QA).getReviewerUserId());
        assertTrue(service.list(gate.getId(), reviewer).isEmpty());
    }

    @Test
    void historyAndReplayRetainUncommittedSnippetAfterFileAndWorkspaceRemoval() throws Exception {
        Files.writeString(Path.of(run.getWorkspaceRoot()).resolve("main/src/main.ts"), "snippet in uncommitted source");
        var command = confirm(gate.getId(), command(null, null, UUID.randomUUID(), "HEAD", "main", "feedback"), assignee);
        var original = service.create(gate.getId(), command, assignee);
        var frontend = service.create(gate.getId(), confirm(gate.getId(), command(null, null, UUID.randomUUID(), "BASE", "frontend", "frontend feedback"), assignee), assignee);
        assertEquals("src/main.ts", frontend.getFilePath());
        assertEquals("frontend", frontend.getRepositoryAlias());
        // The confirmation recorded the uncommitted text, which remains readable after workspace removal.
        try (var paths = Files.walk(Path.of(run.getWorkspaceRoot()).resolve("main"))) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
        }
        setPhase(GateStatus.REWORK_REQUESTED);
        run.setStatus(RunStatus.COMPLETED);
        run.setCurrentNodeId("later");
        run.setClearedAt(Instant.now());
        runRepository.save(run);
        assertEquals(original.getSelectedText(), service.list(gate.getId(), reviewer).getFirst().getSelectedText());
        assertEquals(original.getId(), service.create(gate.getId(), command, assignee).getId());
    }

    @Test
    void devAndQaCommentWithIndependentSlotVersionsAndNoCycleOrGateVersionChange() throws Exception {
        run.setFlowSnapshotJson("{\"nodes\":[{\"id\":\"approval\",\"node_kind\":\"human_approval\","
                + "\"assignee\":\"TEAM_MEMBER\",\"reviewers\":[\"DEV\",\"QA\",\"SA\"]}]}");
        runRepository.save(run);
        gate.setAssigneeRole("TEAM_MEMBER");
        gate = gateInstanceRepository.save(gate);
        var cycle = startReview();
        slots.save(GateReviewSlotEntity.builder().id(UUID.randomUUID()).reviewCycleId(cycle.getId())
                .reviewerRole(TeamRole.DEV).status(GateReviewSlotStatus.PENDING).build());
        User dev = actor(TeamRole.DEV);
        var confirmations = new java.util.HashMap<UUID, CreateGateReviewCommentCommand>();
        for (User actor : List.of(reviewer, dev)) {
            confirmations.put(actor.getId(), confirm(gate.getId(), command(actor.getTeamRole(), 0L, UUID.randomUUID(), "HEAD", "main", "independent"), actor));
        }
        long gateVersion = gateInstanceRepository.findById(gate.getId()).orElseThrow().getResourceVersion();
        try (var executor = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            var actions = List.of(reviewer, dev).stream().map(actor -> executor.submit(() -> {
                ready.countDown();
                assertTrue(start.await(10, TimeUnit.SECONDS));
                return service.create(gate.getId(), confirmations.get(actor.getId()), actor);
            })).toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            for (var action : actions) assertNotNull(action.get(20, TimeUnit.SECONDS).getId());
        }
        assertEquals(0, slot(TeamRole.DEV).getResourceVersion());
        assertEquals(0, slot(TeamRole.QA).getResourceVersion());
        assertEquals(0, slot(TeamRole.SA).getResourceVersion());
        assertEquals(0, cycles.findByGateId(gate.getId()).orElseThrow().getResourceVersion());
        assertEquals(gateVersion, gateInstanceRepository.findById(gate.getId()).orElseThrow().getResourceVersion());
        assertEquals(2, service.list(gate.getId(), dev).size());
    }

    @ParameterizedTest
    @EnumSource(value = GateStatus.class, names = {"APPROVED", "REWORK_REQUESTED", "CANCELLED", "TAKEOVER_IN_PROGRESS"})
    void closedCancelledAndTakeoverGateRejectNewComments(GateStatus phase) {
        setPhase(phase);
        assertThrows(ConflictException.class, () -> service.create(gate.getId(),
                command(null, null, UUID.randomUUID(), "HEAD", "main", "late"), assignee));
        assertTrue(comments.findByGateIdOrderByCreatedAtAscIdAsc(gate.getId()).isEmpty());
        assertEquals(0, jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class));
    }

    @Test
    void twoQaUsersCanDiscussConcurrentlyWithoutClaimingSlot() throws Exception {
        startReview();
        User other = actor(TeamRole.QA);
        var confirmations = new java.util.HashMap<UUID, CreateGateReviewCommentCommand>();
        for (User actor : List.of(reviewer, other)) {
            confirmations.put(actor.getId(), confirm(gate.getId(), command(TeamRole.QA, 0L, UUID.randomUUID(), "HEAD", "main", "race"), actor));
        }
        try (var executor = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            var actions = List.of(reviewer, other).stream().map(actor -> executor.submit(() -> {
                ready.countDown();
                assertTrue(start.await(10, TimeUnit.SECONDS));
                try {
                    return service.create(gate.getId(), confirmations.get(actor.getId()), actor);
                } catch (ConflictException expected) { return null; }
            })).toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            long winners = 0;
            for (var action : actions) if (action.get(20, TimeUnit.SECONDS) != null) winners++;
            assertEquals(2, winners);
        }
        var saved = service.list(gate.getId(), assignee);
        assertEquals(2, saved.size());
        assertNull(slot(TeamRole.QA).getReviewerUserId());
        assertEquals(2, jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class));
    }

    @Test
    void concurrentSameReceiptKeyReturnsOneImmutableResultOutsideFailedTransaction() throws Exception {
        var command = confirm(gate.getId(), command(null, null, UUID.randomUUID(), "HEAD", "main", "race replay"), assignee);
        try (var executor = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            var actions = List.of(1, 2).stream().map(i -> executor.submit(() -> {
                ready.countDown();
                assertTrue(start.await(10, TimeUnit.SECONDS));
                return service.create(gate.getId(), command, assignee);
            })).toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            assertEquals(actions.getFirst().get(20, TimeUnit.SECONDS).getId(), actions.getLast().get(20, TimeUnit.SECONDS).getId());
        }
        assertEquals(1, service.list(gate.getId(), assignee).size());
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class));
    }

    @Test
    void diffDistinguishesSamePathInTwoRepositoriesAndWorkingTreeFromHeadCommit() throws Exception {
        Files.writeString(Path.of(run.getWorkspaceRoot()).resolve("main/README.md"), "uncommitted main");
        Files.writeString(Path.of(run.getWorkspaceRoot()).resolve("frontend/README.md"), "uncommitted frontend");
        var operator = User.builder().id(UUID.randomUUID()).username("admin").globalRole(GlobalRole.ADMIN).enabled(true).build();
        var main = gitReview.buildGateDiff(gate.getId(), "main/README.md", null, operator);
        var frontend = gitReview.buildGateDiff(gate.getId(), "frontend/README.md", null, operator);
        assertEquals("main", main.repositoryAlias());
        assertEquals("frontend", frontend.repositoryAlias());
        assertEquals("README.md", main.filePath());
        assertEquals(main.filePath(), frontend.filePath());
        assertEquals(sha, main.baseSha());
        assertEquals(sha, main.headSha());
        assertEquals(otherSha, frontend.baseSha());
        assertEquals(otherSha, frontend.headSha());
        assertTrue(main.workingTree());
        assertEquals("base main", main.originalContent());
        assertEquals("uncommitted main", main.modifiedContent());
        var json = objectMapper.valueToTree(ru.hgd.sdlc.adapters.rest.runtime.RunOwnerDataController.toGateDiffResponse(main));
        assertEquals("main", json.path("repository_alias").asText());
        assertEquals("README.md", json.path("file_path").asText());
        assertEquals(sha, json.path("base_sha").asText());
        assertEquals(sha, json.path("head_sha").asText());
        assertTrue(json.path("is_working_tree").asBoolean());
        assertEquals("base main", json.path("original_content").asText());
        assertEquals("uncommitted main", json.path("modified_content").asText());
    }

    @ParameterizedTest
    @EnumSource(value = GateStatus.class, names = {"AWAITING_ASSIGNEE_DECISION", "REVIEW_IN_PROGRESS", "AWAITING_FINAL_ASSIGNEE_DECISION"})
    void returnedGateDiffMetadataUsesSavedReviewBaselineInCurrentApprovalPhase(GateStatus phase) throws Exception {
        setPhase(GateStatus.TAKEOVER_IN_PROGRESS);
        Files.writeString(Path.of(run.getWorkspaceRoot()).resolve("main/README.md"), "takeover main commit");
        git(Path.of(run.getWorkspaceRoot()).resolve("main"), "add", "README.md");
        git(Path.of(run.getWorkspaceRoot()).resolve("main"), "commit", "-m", "takeover main");
        String head = git(Path.of(run.getWorkspaceRoot()).resolve("main"), "rev-parse", "HEAD").trim();
        Files.writeString(Path.of(run.getWorkspaceRoot()).resolve("frontend/README.md"), "takeover frontend commit");
        git(Path.of(run.getWorkspaceRoot()).resolve("frontend"), "add", "README.md");
        git(Path.of(run.getWorkspaceRoot()).resolve("frontend"), "commit", "-m", "takeover frontend");
        String frontendHead = git(Path.of(run.getWorkspaceRoot()).resolve("frontend"), "rev-parse", "HEAD").trim();
        assertEquals("", git(Path.of(run.getWorkspaceRoot()).resolve("main"), "status", "--porcelain"));
        assertEquals("", git(Path.of(run.getWorkspaceRoot()).resolve("frontend"), "status", "--porcelain"));

        // Persist the return boundary and its per-repository baseline before entering review on this same gate.
        var updated = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(gate.getPayloadJson());
        updated.put("takeover_completed_at", Instant.now().toString());
        updated.put("takeover_completion_mode", "return_to_gate");
        updated.put("review_base_head_sha", sha);
        updated.putObject("review_base_head_shas").put("main", sha).put("frontend", otherSha);
        gate.setPayloadJson(objectMapper.writeValueAsString(updated));
        gate.setStatus(GateStatus.AWAITING_ASSIGNEE_DECISION);
        gate = gateInstanceRepository.save(gate);
        if (phase == GateStatus.REVIEW_IN_PROGRESS) {
            // Group 6 owns the start-review service; this fixture persists the actual review cycle/phase.
            startReview();
        } else {
            setPhase(phase);
        }
        var operator = User.builder().id(UUID.randomUUID()).username("admin").globalRole(GlobalRole.ADMIN).enabled(true).build();
        var diff = gitReview.buildGateDiff(gate.getId(), "main/README.md", null, operator);
        assertEquals(sha, diff.baseSha());
        assertEquals(head, diff.headSha());
        assertEquals("base main", diff.originalContent());
        assertEquals("takeover main commit", diff.modifiedContent());
        assertTrue(diff.workingTree());
        var frontendDiff = gitReview.buildGateDiff(gate.getId(), "frontend/README.md", null, operator);
        assertEquals(otherSha, frontendDiff.baseSha());
        assertEquals(frontendHead, frontendDiff.headSha());
        assertEquals("base frontend", frontendDiff.originalContent());
        assertEquals("takeover frontend commit", frontendDiff.modifiedContent());
        assertTrue(frontendDiff.workingTree());
        var changes = gitReview.collectGateChanges(gate.getId(), operator);
        assertEquals(2, changes.gitChanges().size());
        assertEquals(java.util.Set.of("main", "frontend"), changes.gitChanges().stream()
                .map(ru.hgd.sdlc.application.execution.result.GitChangeEntry::repoAlias)
                .collect(java.util.stream.Collectors.toSet()));
        assertTrue(changes.gitChanges().stream().allMatch(change -> change.path().equals("README.md")));
    }

    @Test
    void receiptSerializesManagedEntityAfterMutationVersionWasFlushed() {
        var key = UUID.randomUUID();
        var originalVersion = gate.getResourceVersion();
        var result = receiptBoundary().executeInTransaction(gate.getId(), "state", assignee.getId(), key,
                "request", GateInstanceEntity.class, () -> {
                    var current = gateInstanceRepository.findByIdForUpdate(gate.getId()).orElseThrow();
                    current.setStatus(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION);
                    return gateInstanceRepository.save(current);
                });
        assertEquals(originalVersion + 1, result.getResourceVersion());
        var replay = receiptBoundary().executeInTransaction(gate.getId(), "state", assignee.getId(), key,
                "request", GateInstanceEntity.class, () -> { throw new AssertionError("Must replay"); });
        assertEquals(result.getResourceVersion(), replay.getResourceVersion());
    }

    @Test
    void receiptFlushCallbackFreezesGateCycleSlotVersionsBeforeScalarSnapshotAndReplay() {
        var cycle = startReview();
        long originalGateVersion = gate.getResourceVersion();
        var key = UUID.randomUUID();
        var result = receiptBoundary().executeInTransactionWithFlush(gate.getId(), "state", assignee.getId(), key,
                "request", VersionSnapshot.class, flush -> {
                    var currentGate = gateInstanceRepository.findByIdForUpdate(gate.getId()).orElseThrow();
                    var currentCycle = cycles.findByIdForUpdate(cycle.getId()).orElseThrow();
                    var currentSlot = slots.findByIdForUpdate(slot(TeamRole.QA).getId()).orElseThrow();
                    currentSlot.setStatus(GateReviewSlotStatus.APPROVED);
                    currentSlot.setReviewerUserId(reviewer.getId());
                    currentSlot.setReviewerUsername(reviewer.getUsername());
                    currentSlot.setClaimedAt(Instant.now());
                    currentSlot.setDecidedAt(Instant.now());
                    currentSlot = slots.save(currentSlot);
                    currentCycle.setStatus(GateReviewCycleStatus.RETURNED_TO_ASSIGNEE);
                    currentCycle = cycles.save(currentCycle);
                    currentGate.setStatus(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION);
                    currentGate = gateInstanceRepository.save(currentGate);
                    flush.run();
                    return new VersionSnapshot(currentGate.getResourceVersion(), currentCycle.getResourceVersion(), currentSlot.getResourceVersion());
                });
        assertEquals(new VersionSnapshot(originalGateVersion + 1, 1, 1), result);
        assertEquals(result, receiptBoundary().executeInTransactionWithFlush(gate.getId(), "state", assignee.getId(), key,
                "request", VersionSnapshot.class, flush -> { throw new AssertionError("Must replay"); }));
    }

    private record VersionSnapshot(long gateVersion, long cycleVersion, long slotVersion) {}

    private GateReviewRequestReceiptService receiptBoundary() {
        return new GateReviewRequestReceiptService(receipts, objectMapper, transactionManager);
    }

    private User actor(TeamRole role) {
        return User.builder().id(UUID.randomUUID()).username(role.name() + UUID.randomUUID()).enabled(true)
                .teamId(teamId).teamRole(role).build();
    }

    private String initRepository(String alias, String text) throws Exception {
        Path root = Files.createDirectories(Path.of(run.getWorkspaceRoot()).resolve(alias));
        git(root, "init", "-b", "main");
        git(root, "config", "user.name", "Review Test");
        git(root, "config", "user.email", "review@example.com");
        Files.writeString(root.resolve("README.md"), text);
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("src/main.ts"), "snippet in committed source");
        git(root, "add", "README.md", "src/main.ts");
        git(root, "commit", "-m", "base");
        String commit = git(root, "rev-parse", "HEAD").trim();
        repositories.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .alias(alias).repoUrl("file:///unused").targetBranch("main").workBranch("main")
                .selectionOrder(alias.equals("main") ? 0 : 1)
                .baseHeadSha(commit).createdAt(Instant.now()).updatedAt(Instant.now()).build()));
        return commit;
    }

    private String git(Path root, String... args) throws Exception {
        var command = new java.util.ArrayList<>(List.of("git", "-C", root.toString()));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output;
    }

    private GateReviewCycleEntity startReview() {
        var cycle = cycles.save(GateReviewCycleEntity.builder().id(UUID.randomUUID()).gateId(gate.getId())
                .initialVerdict(GateReviewVerdict.REWORK).initialDecisionPayloadJson("{}")
                .initiatedByUserId(assignee.getId()).initiatedByUsername(assignee.getUsername())
                .status(GateReviewCycleStatus.IN_PROGRESS).startedAt(Instant.now()).build());
        for (TeamRole role : List.of(TeamRole.QA, TeamRole.SA)) slots.save(GateReviewSlotEntity.builder()
                .id(UUID.randomUUID()).reviewCycleId(cycle.getId()).reviewerRole(role).status(GateReviewSlotStatus.PENDING).build());
        setPhase(GateStatus.REVIEW_IN_PROGRESS);
        return cycle;
    }

    private GateReviewSlotEntity slot(TeamRole role) {
        return slots.findByCycleId(cycles.findByGateId(gate.getId()).orElseThrow().getId()).stream()
                .filter(slot -> slot.getReviewerRole() == role).findFirst().orElseThrow();
    }

    private void setPhase(GateStatus phase) {
        gate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        gate.setStatus(phase);
        gate = gateInstanceRepository.save(gate);
    }

    private CreateGateReviewCommentCommand confirm(UUID gateId, CreateGateReviewCommentCommand command, User actor) {
        String signature = service.confirmContext(gateId, command, actor);
        assertFalse(signature.isBlank());
        if (gateId.equals(gate.getId())) gate = gateInstanceRepository.findById(gateId).orElseThrow();
        return new CreateGateReviewCommentCommand(command.expectedSlotVersion(), command.reviewerRole(),
                command.repositoryAlias(), command.filePath(), command.diffSide(), command.baseSha(), command.headSha(),
                command.range(), command.selectedText(), command.body(), command.clientRequestId(), command.artifactContext(), signature);
    }

    private CreateGateReviewCommentCommand command(TeamRole role, Long version, UUID requestId, String side, String alias, String body) {
        String commit = alias.equals("frontend") ? otherSha : sha;
        return new CreateGateReviewCommentCommand(version, role, alias, "src/main.ts", side, commit, commit,
                new SelectionRange(1, 1, 1, 8), "snippet", body, requestId);
    }

    private CreateGateReviewCommentCommand replace(CreateGateReviewCommentCommand c, String path, String headSha, SelectionRange range, String text) {
        return new CreateGateReviewCommentCommand(c.expectedSlotVersion(), c.reviewerRole(), c.repositoryAlias(), path,
                c.diffSide(), c.baseSha(), headSha, range, text, c.body(), UUID.randomUUID());
    }
}
