package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.assistant.service.PageDataFence;
import ru.hgd.sdlc.application.assistant.service.RunContextFetcher;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.AuditQueryResult;
import ru.hgd.sdlc.application.execution.service.RuntimeQueryService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// Whole-run freshness gate (RUN_FETCH): the skip key must cover every input of the guarded chain.
class RunContextFetcherTest {

    private AuthorizationService authorizationService;
    private RuntimeQueryService runtimeQueryService;
    private RunContextFetcher fetcher;
    private User user;
    private UUID runId;
    private RunEntity run;

    @BeforeEach
    void setUp() {
        authorizationService = mock(AuthorizationService.class);
        runtimeQueryService = mock(RuntimeQueryService.class);
        org.mockito.Mockito.doCallRealMethod().when(authorizationService).requireRunViewSnapshot(any(), any());
        org.mockito.Mockito.doCallRealMethod().when(runtimeQueryService).findCurrentGateView(any());
        org.mockito.Mockito.doCallRealMethod().when(runtimeQueryService).findAuditPage(any(), any(), any(), any(), any(), anyInt());
        org.mockito.Mockito.doCallRealMethod().when(runtimeQueryService).findArtifactViews(any());
        org.mockito.Mockito.doCallRealMethod().when(runtimeQueryService).findRepositoryViews(any());
        fetcher = new RunContextFetcher(authorizationService, runtimeQueryService,
                mock(ExecutionNodeExecutionRepository.class), new ObjectMapper());
        user = User.builder().id(UUID.randomUUID()).build();
        runId = UUID.randomUUID();
        // Terminal run: runFreshnessToken stays byte-identical across turns.
        run = RunEntity.builder()
                .id(runId).projectId(UUID.randomUUID()).status(RunStatus.COMPLETED)
                .currentNodeId(null).flowCanonicalName("flow-A")
                .createdAt(Instant.now()).build();

        when(authorizationService.requireRunView(runId, user)).thenReturn(run);
        when(authorizationService.requireProjectView(run.getProjectId(), user))
                .thenReturn(Project.builder().id(run.getProjectId()).name("P")
                        .status(ProjectStatus.ACTIVE).build());
        when(runtimeQueryService.findCurrentGate(any())).thenReturn(Optional.empty());
        when(runtimeQueryService.findAuditEvents(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(new AuditQueryResult(List.of(), null, false));
    }

    /** One assistant turn: authorize + fetch run blocks onto a fresh budget with the session dedup. */
    private String turn(AssistantScreen screen, ContextDedup dedup) {
        ChatContext context = new ChatContext(
                "q",
                new ChatContext.UiContext(screen, "/runs/" + runId, "view", null),
                List.of(new ChatContext.EntityId("RUN", runId.toString())));
        RunContextFetcher.Authorized authorized = fetcher.authorizeAndCollect(context, user);
        StringBuilder blocks = new StringBuilder();
        fetcher.fetchRunBlocks(blocks, authorized, user, screen,
                new PageDataFence.Budget(PageDataFence.TOTAL_PAGE_DATA_BUDGET),
                new LinkedHashMap<>(), new LinkedHashSet<>(), dedup, null);
        return blocks.toString();
    }

    @Test
    void runFetchGateReopensOnScreenChangeDespiteStableRunRow() {
        SetBackedDedup dedup = new SetBackedDedup();
        String console1 = turn(AssistantScreen.RUN_CONSOLE, dedup);
        String console2 = turn(AssistantScreen.RUN_CONSOLE, dedup);
        verify(runtimeQueryService, times(1))
                .findAuditEvents(any(), any(), any(), any(), any(), anyInt());

        assertTrue(console1.contains("failure-first"), console1);
        assertTrue(console2.isEmpty(), "same screen + unchanged run must skip the chain: " + console2);

        // Same conversation, same unchanged run, different screen: the screen-shaped audit
        // fetch must run again, not answer from the run-screen failure-first block.
        String auditRuntime = turn(AssistantScreen.AUDIT_RUNTIME, dedup);
        verify(runtimeQueryService, times(2))
                .findAuditEvents(any(), any(), any(), any(), any(), anyInt());
        assertFalse(auditRuntime.contains("failure-first"), auditRuntime);

        turn(AssistantScreen.AUDIT_AGENT, dedup);
        verify(runtimeQueryService, times(1))
                .findAuditEvents(eq(runId), isNull(), isNull(), eq("AGENT"), isNull(), eq(10));
    }

    @Test
    void runFetchGateReopensWhenAuditRowsGrowUnderFrozenRunRow() {
        when(runtimeQueryService.countAuditEvents(runId)).thenReturn(5L, 5L, 7L);
        SetBackedDedup dedup = new SetBackedDedup();
        turn(AssistantScreen.RUN_CONSOLE, dedup);
        turn(AssistantScreen.RUN_CONSOLE, dedup);
        verify(runtimeQueryService, times(1))
                .findAuditEvents(any(), any(), any(), any(), any(), anyInt());

        turn(AssistantScreen.RUN_CONSOLE, dedup);
        verify(runtimeQueryService, times(2))
                .findAuditEvents(any(), any(), any(), any(), any(), anyInt());
    }

    private static final class SetBackedDedup implements ContextDedup {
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
}
