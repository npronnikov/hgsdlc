package ru.hgd.sdlc.adapters.rest.repochat;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.repochat.port.out.RepoChatAgentPort;
import ru.hgd.sdlc.application.repochat.service.RepoChatCleanupJob;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.repochat.RepoChatMode;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Чат по репозиторию через REST: настоящий clone bare-репозитория во временную песочницу,
 * подменённый агент. Проверяются жизненный цикл, ход с историей, изменения/патч и доступ владельца.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RepoChatControllerTest extends RuntimeIntegrationTestBase {

    @MockBean
    RepoChatAgentPort agentPort;

    @Autowired
    RepoChatCleanupJob cleanupJob;

    private String admin;
    private Project project;
    private Path workspaceRoot;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        workspaceRoot = tempDir.resolve("workspace");
        configureRuntime(workspaceRoot, null);
        Path remote = initGitRemoteRepoOnce();
        project = createProject(remote.toAbsolutePath().toString());
        admin = loginAsAdmin();
        when(agentPort.agentSettingsRelativePaths()).thenReturn(List.of(".claude/settings.json", ".codex/settings.json"));
        when(agentPort.modelCatalog()).thenReturn(new AssistantChatModels(
                List.of(new AssistantChatModels.Model("m1", "Model 1", null)), "m1"));
    }

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("DELETE FROM repo_chat_messages");
        jdbcTemplate.update("DELETE FROM repo_chats");
    }

    @Test
    void listsRemoteBranchesOfProjectRepository() throws Exception {
        JsonNode branches = json(get("/api/repo-chats/branches?project_id=" + project.getId()));
        assertThat(branches.path("branches")).isNotEmpty();
        assertThat(branches.path("default_branch").asText()).isNotBlank();
        assertThat(branches.path("branches").toString()).contains(branches.path("default_branch").asText());
    }

    @Test
    void runsInitialMessageWithoutAnOpenStream() throws Exception {
        doAnswer(invocation -> {
            invocation.<AcpTurnListener>getArgument(7).onMessage("Готово");
            return "end_turn";
        }).when(agentPort).prompt(any(), any(), any(), eq("Первое задание"), isNull(),
                eq(RepoChatMode.EDIT), eq("m1"), any());
        JsonNode chat = json(post("/api/repo-chats").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("project_id", project.getId(),
                        "initial_message", Map.of("message", "Первое задание", "mode", "edit", "model", "m1")))));
        String path = "/api/repo-chats/" + chat.path("id").asText();
        assertThat(json(get(path + "/messages")).get(0).path("content").asText()).isEqualTo("Первое задание");

        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(60)).untilAsserted(() -> {
            JsonNode history = json(get(path + "/messages"));
            assertThat(history).hasSize(2);
            assertThat(history.get(1).path("content").asText()).isEqualTo("Готово");
        });
    }

    @Test
    void searchesChatsByMessageContent() throws Exception {
        String chatId = createReadyChat();
        doAnswer(invocation -> {
            AcpTurnListener listener = invocation.getArgument(7);
            listener.onMessage("Ищите в модуле Авторизация_100%");
            return "end_turn";
        }).when(agentPort).prompt(eq(UUID.fromString(chatId)), any(), any(), eq("Где логин?"),
                isNull(), eq(RepoChatMode.EDIT), eq("m1"), any());
        streamTurn(chatId, Map.of("message", "Где логин?", "mode", "edit", "model", "m1"));

        assertThat(json(get("/api/repo-chats/search?q=авторизация_100"))).hasSize(1);
        assertThat(json(get("/api/repo-chats/search?q=где ЛОГИН")).get(0).asText()).isEqualTo(chatId);
        assertThat(json(get("/api/repo-chats/search?details=true&q=где ЛОГИН")).get(0).get("id").asText()).isEqualTo(chatId);
        assertThat(json(get("/api/repo-chats/search?q=100_"))).isEmpty();
        assertThat(json(get("/api/repo-chats/search?q=нет такого"))).isEmpty();
        assertThat(json(get("/api/repo-chats/search?q= "))).isEmpty();
    }

    @Test
    void hidesOwnChatFromListAndSearchAfterProjectMovesTeams() throws Exception {
        var member = createTeamUser("chat-member-" + UUID.randomUUID(), "test", TeamRole.TEAM_MEMBER, project.getTeamId());
        String token = login(member.getUsername(), "test");
        String chatId = createChat(token);
        assertThat(awaitPrepared(chatId, token).path("status").asText()).isEqualTo("ready");
        jdbcTemplate.update("insert into repo_chat_messages (id, chat_id, role, content, created_at) "
                + "values (?, ?, 'USER', 'needle', CURRENT_TIMESTAMP)", UUID.randomUUID(), UUID.fromString(chatId));
        assertThat(json(get("/api/repo-chats"), token)).hasSize(1);
        assertThat(json(get("/api/repo-chats/search?q=needle"), token)).hasSize(1);

        project.setTeamId(createTeam("moved-" + UUID.randomUUID()).getId());
        projectRepository.save(project);
        assertThat(json(get("/api/repo-chats"), token)).isEmpty();
        assertThat(json(get("/api/repo-chats/search?q=needle"), token)).isEmpty();
    }

    @Test
    void preparesSandboxStreamsTurnAndExportsPatch() throws Exception {
        String chatId = createReadyChat();
        Path repoRoot = workspaceRoot.resolve("repo-chats").resolve(chatId).resolve("main");
        assertThat(repoRoot.resolve("README.md")).exists();
        assertThat(Files.readString(repoRoot.resolve(".git/config"))).doesNotContain("test-token");

        doAnswer(invocation -> {
            Path root = invocation.getArgument(2);
            Files.writeString(root.resolve("README.md"), "# Changed by agent\n");
            Files.createDirectories(root.resolve(".codex"));
            Files.writeString(root.resolve(".codex/settings.json"), "{}");
            // настройки агента, бывшего рантайм-агентом до смены настроек, тоже не считаются изменением
            Files.createDirectories(root.resolve(".claude"));
            Files.writeString(root.resolve(".claude/settings.json"), "{}");
            AcpTurnListener listener = invocation.getArgument(7);
            listener.onToolCall("t1", "Edit README.md", "edit", "completed");
            listener.onMessage("Готово");
            return "end_turn";
        }).when(agentPort).prompt(eq(UUID.fromString(chatId)), any(), any(), eq("Поправь README"),
                isNull(), eq(RepoChatMode.EDIT), eq("m1"), any());

        List<JsonNode> events = streamTurn(chatId, Map.of("message", "Поправь README", "mode", "edit", "model", "m1"));

        assertThat(events).extracting(e -> e.path("type").asText()).containsSubsequence("tool_call", "message", "done");
        JsonNode messages = json(get("/api/repo-chats/" + chatId + "/messages"));
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).path("role").asText()).isEqualTo("user");
        assertThat(messages.get(0).path("mode").asText()).isEqualTo("edit");
        assertThat(messages.get(1).path("content").asText()).isEqualTo("Готово");
        assertThat(json(get("/api/repo-chats/" + chatId)).path("title").asText()).isEqualTo("Поправь README");

        JsonNode changes = json(get("/api/repo-chats/" + chatId + "/changes"));
        assertThat(changes).hasSize(1);
        assertThat(changes.get(0).path("path").asText()).isEqualTo("README.md");
        assertThat(json(get("/api/repo-chats/" + chatId + "/diff?path=README.md")).path("diff").asText())
                .contains("+# Changed by agent");

        MvcResult patch = mockMvc.perform(get("/api/repo-chats/" + chatId + "/patch")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"main-chat-" + chatId.substring(0, 8) + ".patch\""))
                .andReturn();
        String patchText = patch.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(patchText).contains("README.md").doesNotContain(".codex/settings.json")
                .doesNotContain(".claude/settings.json");
    }

    @Test
    void coldSessionGetsRecentHistory() throws Exception {
        String chatId = createReadyChat();
        when(agentPort.prompt(any(), any(), any(), anyString(), any(), any(), any(), any())).thenReturn("end_turn");

        streamTurn(chatId, Map.of("message", "Первый вопрос"));
        streamTurn(chatId, Map.of("message", "Второй вопрос"));

        verify(agentPort).prompt(eq(UUID.fromString(chatId)), any(), any(), eq("Первый вопрос"),
                isNull(), eq(RepoChatMode.PLAN), isNull(), any());
        verify(agentPort).prompt(eq(UUID.fromString(chatId)), any(), any(), eq("Второй вопрос"),
                org.mockito.ArgumentMatchers.contains("Пользователь: Первый вопрос"),
                eq(RepoChatMode.PLAN), isNull(), any());
    }

    @Test
    void turnKeepsRunningWithoutClientAndCanBeReattached() throws Exception {
        String chatId = createReadyChat();
        java.util.concurrent.CountDownLatch firstChunkSent = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation -> {
            AcpTurnListener listener = invocation.getArgument(7);
            listener.onMessage("Часть 1.");
            firstChunkSent.countDown();
            assertThat(release.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            listener.onMessage(" Часть 2.");
            return "end_turn";
        }).when(agentPort).prompt(eq(UUID.fromString(chatId)), any(), any(), eq("Долгая задача"),
                isNull(), eq(RepoChatMode.EDIT), isNull(), any());

        // первый клиент запускает ход и «уходит»: его стрим никто не дочитывает
        mockMvc.perform(post("/api/repo-chats/" + chatId + "/messages/stream")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "Долгая задача", "mode", "edit"))))
                .andExpect(request().asyncStarted());
        assertThat(firstChunkSent.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

        assertThat(json(get("/api/repo-chats/" + chatId)).path("turn_active").asBoolean()).isTrue();
        assertThat(json(get("/api/repo-chats")).get(0).path("turn_active").asBoolean()).isTrue();
        mockMvc.perform(post("/api/repo-chats/" + chatId + "/messages/stream")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "Ещё одна"))))
                .andExpect(status().isConflict());

        // повторное подключение: накопленное + живое
        MvcResult attached = mockMvc.perform(post("/api/repo-chats/" + chatId + "/turn/attach")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(request().asyncStarted())
                .andReturn();
        release.countDown();
        List<JsonNode> events = ndjson(mockMvc.perform(asyncDispatch(attached)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));

        // подписка attach может успеть только после второго чанка: тогда повтор отдаёт оба
        // куска склеенными. Проверяется полный текст и порядок, а не разбиение на чанки.
        String replayedText = events.stream()
                .filter(e -> "message".equals(e.path("type").asText()))
                .map(e -> e.path("text").asText())
                .collect(java.util.stream.Collectors.joining());
        assertThat(replayedText).isEqualTo("Часть 1. Часть 2.");
        assertThat(events.get(events.size() - 1).path("type").asText()).isEqualTo("done");
        org.mockito.Mockito.verify(agentPort, org.mockito.Mockito.never()).cancel(any());
        assertThat(json(get("/api/repo-chats/" + chatId)).path("turn_active").asBoolean()).isFalse();
        JsonNode messages = json(get("/api/repo-chats/" + chatId + "/messages"));
        assertThat(messages.get(1).path("content").asText()).isEqualTo("Часть 1. Часть 2.");
        assertThat(messages.get(1).path("error").asBoolean()).isFalse();
    }

    @Test
    void agentQuestionIsStreamedAnsweredAndKeptInHistory() throws Exception {
        String chatId = createReadyChat();
        doAnswer(invocation -> {
            AcpTurnListener listener = invocation.getArgument(7);
            listener.onMessage("Уточню.");
            Map<String, String> answer = listener.onUserQuestion(new ru.hgd.sdlc.application.execution.acp.AcpUserQuestion(
                    "call-1", List.of(new ru.hgd.sdlc.application.execution.acp.AcpUserQuestion.Question(
                            "Тесты", "Где хранить тесты?", false,
                            List.of(new ru.hgd.sdlc.application.execution.acp.AcpUserQuestion.Option("tests/", null),
                                    new ru.hgd.sdlc.application.execution.acp.AcpUserQuestion.Option("Рядом", null))))))
                    .toCompletableFuture().get(30, java.util.concurrent.TimeUnit.SECONDS);
            listener.onMessage("Кладу в " + answer.get("0"));
            return "end_turn";
        }).when(agentPort).prompt(eq(UUID.fromString(chatId)), any(), any(), eq("Добавь тесты"),
                isNull(), eq(RepoChatMode.PLAN), isNull(), any());

        MvcResult started = mockMvc.perform(post("/api/repo-chats/" + chatId + "/messages/stream")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "Добавь тесты"))))
                .andExpect(request().asyncStarted())
                .andReturn();
        String questionId = awaitQuestionId(started);
        JsonNode chat = json(get("/api/repo-chats/" + chatId));
        assertThat(chat.path("awaiting_answer").asBoolean()).isTrue();

        mockMvc.perform(post("/api/repo-chats/" + chatId + "/questions/" + questionId + "/answer")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("answers", Map.of("5", "x")))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/repo-chats/" + chatId + "/questions/" + questionId + "/answer")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("answers", Map.of("0", "tests/")))))
                .andExpect(status().isNoContent());

        List<JsonNode> events = ndjson(mockMvc.perform(asyncDispatch(started)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        JsonNode question = events.stream().filter(e -> "question".equals(e.path("type").asText())).findFirst().orElseThrow();
        assertThat(question.path("questions").get(0).path("question").asText()).isEqualTo("Где хранить тесты?");
        assertThat(question.path("questions").get(0).path("options").get(1).path("label").asText()).isEqualTo("Рядом");
        assertThat(events).extracting(e -> e.path("type").asText())
                .containsSubsequence("message", "question", "question_answered", "message", "done");
        assertThat(json(get("/api/repo-chats/" + chatId)).path("awaiting_answer").asBoolean()).isFalse();
        String reply = json(get("/api/repo-chats/" + chatId + "/messages")).get(1).path("content").asText();
        assertThat(reply).contains("Где хранить тесты?").contains("**Ответ:** tests/").endsWith("Кладу в tests/");
        mockMvc.perform(post("/api/repo-chats/" + chatId + "/questions/" + questionId + "/answer")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("skip", true))))
                .andExpect(status().isNotFound());
    }

    @Test
    void cancelledTurnEndsAsInterruptedReplyNotError() throws Exception {
        String chatId = createReadyChat();
        java.util.concurrent.CountDownLatch firstChunkSent = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch cancelled = new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation -> {
            cancelled.countDown();
            return null;
        }).when(agentPort).cancel(UUID.fromString(chatId));
        // адаптер обрывает ход исключением ACP_CLIENT_GONE, а не stopReason "cancelled"
        doAnswer(invocation -> {
            AcpTurnListener listener = invocation.getArgument(7);
            listener.onMessage("Начал.");
            firstChunkSent.countDown();
            assertThat(cancelled.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            throw new ru.hgd.sdlc.application.execution.exception.AcpRuntimeException(
                    "ACP_CLIENT_GONE", "cancelled by user");
        }).when(agentPort).prompt(eq(UUID.fromString(chatId)), any(), any(), eq("Долгая задача"),
                isNull(), eq(RepoChatMode.PLAN), isNull(), any());

        MvcResult started = mockMvc.perform(post("/api/repo-chats/" + chatId + "/messages/stream")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "Долгая задача"))))
                .andExpect(request().asyncStarted())
                .andReturn();
        assertThat(firstChunkSent.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        mockMvc.perform(post("/api/repo-chats/" + chatId + "/cancel").header("Authorization", "Bearer " + admin))
                .andExpect(status().isAccepted());

        List<JsonNode> events = ndjson(mockMvc.perform(asyncDispatch(started)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(events).extracting(e -> e.path("type").asText()).contains("done").doesNotContain("error");
        JsonNode done = events.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow();
        assertThat(done.path("stop_reason").asText()).isEqualTo("cancelled");
        JsonNode reply = json(get("/api/repo-chats/" + chatId + "/messages")).get(1);
        assertThat(reply.path("content").asText()).startsWith("Начал.").contains("ответ прерван");
        assertThat(reply.path("error").asBoolean()).isFalse();
        assertThat(json(get("/api/repo-chats/" + chatId)).path("turn_active").asBoolean()).isFalse();
    }

    @Test
    void cleanupRetriesDeletedSandboxAndPreservesReadyChat() throws Exception {
        String deleted = createReadyChat();
        String ready = createReadyChat();
        mockMvc.perform(delete("/api/repo-chats/" + deleted).header("Authorization", "Bearer " + admin))
                .andExpect(status().isNoContent());
        Path root = workspaceRoot.resolve("repo-chats");
        Files.createDirectories(root.resolve(deleted));
        Files.writeString(root.resolve(deleted).resolve("remaining.txt"), "pending cleanup");

        cleanupJob.closeIdleChats();

        assertThat(root.resolve(deleted)).doesNotExist();
        assertThat(root.resolve(ready)).isDirectory();
    }

    @Test
    void deletingChatDuringTurnEndsItAsCancelledWithoutSavingReply() throws Exception {
        String chatId = createReadyChat();
        java.util.concurrent.CountDownLatch firstChunkSent = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch evicted = new java.util.concurrent.CountDownLatch(1);
        doAnswer(invocation -> {
            evicted.countDown();
            return null;
        }).when(agentPort).evict(UUID.fromString(chatId));
        doAnswer(invocation -> {
            AcpTurnListener listener = invocation.getArgument(7);
            listener.onMessage("Начал.");
            firstChunkSent.countDown();
            assertThat(evicted.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            throw new ru.hgd.sdlc.application.execution.exception.AcpRuntimeException(
                    "ACP_IO_FAILED", "agent process stopped");
        }).when(agentPort).prompt(eq(UUID.fromString(chatId)), any(), any(), eq("Долгая задача"),
                isNull(), eq(RepoChatMode.PLAN), isNull(), any());

        MvcResult started = mockMvc.perform(post("/api/repo-chats/" + chatId + "/messages/stream")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "Долгая задача"))))
                .andExpect(request().asyncStarted())
                .andReturn();
        assertThat(firstChunkSent.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        mockMvc.perform(delete("/api/repo-chats/" + chatId).header("Authorization", "Bearer " + admin))
                .andExpect(status().isNoContent());

        List<JsonNode> events = ndjson(mockMvc.perform(asyncDispatch(started)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        JsonNode done = events.stream().filter(e -> "done".equals(e.path("type").asText())).findFirst().orElseThrow();
        assertThat(done.path("stop_reason").asText()).isEqualTo("cancelled");
        assertThat(events).extracting(e -> e.path("type").asText()).doesNotContain("error");
        Integer agentReplies = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM repo_chat_messages WHERE chat_id = ? AND role = 'AGENT'",
                Integer.class, UUID.fromString(chatId));
        assertThat(agentReplies).isZero();
    }

    private String awaitQuestionId(MvcResult started) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            for (JsonNode event : ndjson(started.getResponse().getContentAsString(StandardCharsets.UTF_8))) {
                if ("question".equals(event.path("type").asText())) {
                    return event.path("question_id").asText();
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("question event not streamed");
    }

    @Test
    void attachWithoutRunningTurnReportsNoActiveTurn() throws Exception {
        String chatId = createReadyChat();
        MvcResult attached = mockMvc.perform(post("/api/repo-chats/" + chatId + "/turn/attach")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(request().asyncStarted())
                .andReturn();
        List<JsonNode> events = ndjson(mockMvc.perform(asyncDispatch(attached)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(events).hasSize(1);
        assertThat(events.get(0).path("stop_reason").asText()).isEqualTo("no_active_turn");
    }

    @Test
    void foreignChatIsNotFoundAndDeleteRemovesSandbox() throws Exception {
        String chatId = createReadyChat();
        String other = loginAsTestUser();

        mockMvc.perform(get("/api/repo-chats/" + chatId).header("Authorization", "Bearer " + other))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/repo-chats/" + chatId + "/patch").header("Authorization", "Bearer " + other))
                .andExpect(status().isNotFound());
        assertThat(json(get("/api/repo-chats"), other)).isEmpty();

        mockMvc.perform(delete("/api/repo-chats/" + chatId).header("Authorization", "Bearer " + admin))
                .andExpect(status().isNoContent());
        assertThat(workspaceRoot.resolve("repo-chats").resolve(chatId)).doesNotExist();
        verify(agentPort).evict(UUID.fromString(chatId));
        mockMvc.perform(get("/api/repo-chats/" + chatId).header("Authorization", "Bearer " + admin))
                .andExpect(status().isNotFound());
    }

    @Test
    void validatesCreationAndTurnInput() throws Exception {
        mockMvc.perform(post("/api/repo-chats").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "project_id", project.getId().toString(), "repository_alias", "missing"))))
                .andExpect(status().isBadRequest());

        String chatId = createReadyChat();
        mockMvc.perform(post("/api/repo-chats/" + chatId + "/messages/stream")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "  "))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/repo-chats/" + chatId + "/messages/stream")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "hi", "mode", "auto"))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/repo-chats/" + chatId + "/patch").header("Authorization", "Bearer " + admin))
                .andExpect(status().isBadRequest());
    }

    @Test
    void failedCloneMarksChatFailed() throws Exception {
        jdbcTemplate.update("UPDATE project_repositories SET repo_url = ? WHERE project_id = ?",
                tempDir.resolve("missing.git").toString(), project.getId());
        String chatId = createChat();
        JsonNode chat = awaitPrepared(chatId);
        assertThat(chat.path("status").asText()).isEqualTo("failed");
        assertThat(chat.path("error_message").asText()).startsWith("git clone failed");
        assertThat(workspaceRoot.resolve("repo-chats").resolve(chatId).resolve("main")).doesNotExist();
    }

    private String createReadyChat() throws Exception {
        String chatId = createChat();
        assertThat(awaitPrepared(chatId).path("status").asText()).isEqualTo("ready");
        return chatId;
    }

    private String createChat() throws Exception {
        return createChat(admin);
    }

    private String createChat(String token) throws Exception {
        String response = mockMvc.perform(post("/api/repo-chats").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("project_id", project.getId().toString()))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode chat = objectMapper.readTree(response).path("data");
        assertThat(chat.path("base_branch").asText()).isEqualTo("main");
        return chat.path("id").asText();
    }

    private JsonNode awaitPrepared(String chatId) throws Exception {
        return awaitPrepared(chatId, admin);
    }

    private JsonNode awaitPrepared(String chatId, String token) throws Exception {
        long deadline = System.currentTimeMillis() + 60_000;
        while (true) {
            JsonNode chat = json(get("/api/repo-chats/" + chatId), token);
            if (!"preparing".equals(chat.path("status").asText()) || System.currentTimeMillis() > deadline) {
                return chat;
            }
            Thread.sleep(100);
        }
    }

    private List<JsonNode> streamTurn(String chatId, Map<String, String> body) throws Exception {
        MvcResult started = mockMvc.perform(post("/api/repo-chats/" + chatId + "/messages/stream")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(request().asyncStarted())
                .andReturn();
        return ndjson(mockMvc.perform(asyncDispatch(started)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private List<JsonNode> ndjson(String body) {
        return body.lines().filter(line -> !line.isBlank()).map(line -> {
            try {
                return objectMapper.readTree(line);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }).filter(event -> !"ping".equals(event.path("type").asText())).toList();
    }

    private JsonNode json(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
            throws Exception {
        return json(request, admin);
    }

    private JsonNode json(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                          String token) throws Exception {
        String body = mockMvc.perform(request.header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body).path("data");
    }
}
