package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCapacityScheduler;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.application.execution.RuntimeRecoveryInitializer;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.service.RuntimeExecutorSizing;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=api",
        "spring.datasource.url=jdbc:h2:mem:hgsdlc_api_role;MODE=PostgreSQL"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class ApiRoleContextTest {
    private static final String TEMP_DIRECTORY_PROPERTY = "java.io.tmpdir";
    private static Path tempDirectory;
    private static Path orphanWorkspace;
    private static String previousTempDirectory;

    @Autowired
    ApplicationContext context;

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper json;

    @DynamicPropertySource
    static void createOrphanWorkspaceBeforeContextStarts(DynamicPropertyRegistry registry) throws IOException {
        tempDirectory = Files.createTempDirectory("hgsdlc-api-role-test-");
        orphanWorkspace = Files.createDirectory(tempDirectory.resolve("hgsdlc-assistant-orphan"));
        previousTempDirectory = System.setProperty(TEMP_DIRECTORY_PROPERTY, tempDirectory.toString());
    }

    @AfterAll
    static void deleteWorkspaceFixture() throws IOException {
        if (orphanWorkspace != null) {
            System.setProperty(TEMP_DIRECTORY_PROPERTY, previousTempDirectory);
            Files.deleteIfExists(orphanWorkspace);
            Files.deleteIfExists(tempDirectory);
        }
    }

    @Test
    void apiKeepsMvcWithoutWorkerBackgroundTasks() {
        assertThat(context.getBeansOfType(RuntimeRecoveryInitializer.class)).isEmpty();
        assertThat(context.getBeansOfType(AcpCapacityScheduler.class)).isEmpty();
        assertThat(context.getBeansOfType(AcpProcessSweeper.class)).isEmpty();
        assertThat(context.getBeansOfType(RunScheduleDispatchJob.class)).isEmpty();
        assertThat(context.getBeansOfType(RunWorkspaceCleanupJob.class)).isEmpty();
        assertThat(context.getBeansOfType(ServerMetricSamplerJob.class)).isEmpty();
        assertThat(context.getBeansOfType(RuntimeExecutorSizing.class)).isEmpty();
        assertThat(context.getBeansOfType(ScheduledTaskHolder.class).values())
                .allSatisfy(holder -> assertThat(holder.getScheduledTasks()).isEmpty());
        assertThat(context.getBean(RuntimeStartupAdmission.class).isReady()).isFalse();
        assertThat(context.getBean("applicationTaskExecutor")).isInstanceOf(AsyncTaskExecutor.class);
        assertThat(context.getBeansOfType(StaticFrontendController.class)).isEmpty();
    }

    @Test
    void apiStartupDoesNotRemoveAssistantWorkspaces() {
        assertThat(orphanWorkspace).isDirectory();
    }

    @Test
    void authenticatedNdjsonStreamUsesMvcAsyncInApiRole() throws Exception {
        String login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"test","password":"test"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").isString())
                .andReturn().getResponse().getContentAsString();
        String token = json.readTree(login).path("data").path("token").asText();

        String conversation = mvc.perform(post("/api/assistant/conversations")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String conversationId = json.readTree(conversation).path("data").path("id").asText();
        var pending = mvc.perform(post("/api/assistant/conversations/{id}/chat/stream", conversationId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mvc.perform(asyncDispatch(pending))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_NDJSON))
                .andExpect(jsonPath("$.type").value("error"))
                .andExpect(jsonPath("$.code").value("validation_error"));
    }
}
