package ru.hgd.sdlc.benchmark.suite;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.benchmark.suite.BenchBaseShaResolver;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/** Бюджеты ls-remote, точное сопоставление refs/heads/<base_ref>, fail-fast на недоступном remote. */
class BenchBaseShaResolverTest {

    private static final UUID PROJECT_ID = UUID.fromString("8f3c2a1e-6b0b-4c9a-9d2e-000000000001");
    private static final UUID LOG_SCOPE_ID = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final String REPO_URL = "https://git.example/repo.git";

    private final ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
    private final ProjectRepositoryRefRepository refRepository =
            Mockito.mock(ProjectRepositoryRefRepository.class);
    private final ScmProviderConfigService scmProviderConfigService =
            Mockito.mock(ScmProviderConfigService.class);
    private final ScmGitAuthService scmGitAuthService = Mockito.mock(ScmGitAuthService.class);
    private final ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
    private final SettingsService settingsService = Mockito.mock(SettingsService.class);
    private final WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
    private final FakeClock clock = new FakeClock();

    private BenchBaseShaResolver resolver;
    private long secondsPerRemoteCall = 0;
    private Function<String, String> stdoutFor = ref -> sha(ref) + "\trefs/heads/" + ref;

    @BeforeEach
    void setUp() throws Exception {
        resolver = new BenchBaseShaResolver(projectRepository, refRepository, scmProviderConfigService,
                scmGitAuthService, processExecutionPort, settingsService, workspaceFs, clock);
        Mockito.when(projectRepository.findById(PROJECT_ID)).thenReturn(java.util.Optional.of(
                Project.builder().id(PROJECT_ID).name("bench").build()));
        ProjectRepositoryEntity repository = new ProjectRepositoryEntity();
        repository.setAlias("main");
        repository.setRepoUrl(REPO_URL);
        Mockito.when(refRepository.findByProjectIdOrderByAliasAsc(PROJECT_ID)).thenReturn(List.of(repository));
        Mockito.when(settingsService.getWorkspaceRoot()).thenReturn("/ws");
        Mockito.when(processExecutionPort.execute(Mockito.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            String ref = request.command().getLast();
            clock.advanceSeconds(secondsPerRemoteCall);
            return new ProcessExecutionPort.ProcessExecutionResult(
                    0, stdoutFor.apply(ref), "", null, null);
        });
    }

    @Test
    void resolvesEachRefWithThirtySecondTimeout() throws Exception {
        Map<String, String> resolved = resolver.resolveBaseShas(
                PROJECT_ID, List.of("main", "dev"), LOG_SCOPE_ID);

        Assertions.assertEquals(sha("main"), resolved.get("main"));
        Assertions.assertEquals(sha("dev"), resolved.get("dev"));
        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> captor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.verify(processExecutionPort, Mockito.times(2)).execute(captor.capture());
        Assertions.assertTrue(captor.getAllValues().stream()
                .allMatch(request -> request.timeoutSeconds() == 30));
    }

    @Test
    void exactBranchMatchOnlyTailMatchingIsRejected() throws Exception {
        // ls-remote-патч «main» матчит и remotes/tags — пинить базу на них нельзя
        stdoutFor = ref -> "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\trefs/remotes/origin/" + ref + "\n"
                + "cccccccccccccccccccccccccccccccccccccccc\trefs/tags/" + ref + "\n"
                + sha(ref) + "\trefs/heads/" + ref;

        Map<String, String> resolved = resolver.resolveBaseShas(PROJECT_ID, List.of("main"), LOG_SCOPE_ID);

        Assertions.assertEquals(sha("main"), resolved.get("main"));
    }

    @Test
    void renamedBranchWithoutExactHeadMatchFails() throws Exception {
        stdoutFor = ref -> "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\trefs/remotes/origin/old-" + ref + "\n"
                + "cccccccccccccccccccccccccccccccccccccccc\trefs/tags/v0.1";

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> resolver.resolveBaseShas(PROJECT_ID, List.of("main"), LOG_SCOPE_ID));

        Assertions.assertTrue(ex.getMessage().contains("failed to resolve base_ref 'main'"), ex.getMessage());
    }

    @Test
    void unreachableRemoteFailsFastWithoutRetries() throws Exception {
        Mockito.doAnswer(invocation -> {
            clock.advanceSeconds(secondsPerRemoteCall);
            return new ProcessExecutionPort.ProcessExecutionResult(128, "", "Connection timed out", null, null);
        }).when(processExecutionPort).execute(Mockito.any());

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> resolver.resolveBaseShas(PROJECT_ID, List.of("main"), LOG_SCOPE_ID));

        Assertions.assertTrue(ex.getMessage().contains("failed to resolve base_ref 'main'"), ex.getMessage());
        Mockito.verify(processExecutionPort, Mockito.times(1)).execute(Mockito.any());
    }

    @Test
    void aggregateBudgetScalesWithRefCount() throws Exception {
        // 40 рефов × 3с = 120с работы против бюджета max(60, 2×40)=80с → отсечка на 27-м рефe
        secondsPerRemoteCall = 3;
        List<String> refs = refList(40);

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> resolver.resolveBaseShas(PROJECT_ID, refs, LOG_SCOPE_ID));

        Assertions.assertTrue(ex.getMessage().contains("budget of 80s exhausted"), ex.getMessage());
        Mockito.verify(processExecutionPort, Mockito.times(27)).execute(Mockito.any());
    }

    @Test
    void aggregateBudgetNeverBelowSixtySeconds() throws Exception {
        // 10 рефов × 7с = 70с против min-бюджета 60с (2×10=20 < 60)
        secondsPerRemoteCall = 7;
        List<String> refs = refList(10);

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> resolver.resolveBaseShas(PROJECT_ID, refs, LOG_SCOPE_ID));

        Assertions.assertTrue(ex.getMessage().contains("budget of 60s exhausted"), ex.getMessage());
    }

    @Test
    void aggregateBudgetCappedAtThreeHundredSeconds() throws Exception {
        // 200 рефов × 2с = 400с работы против капа min(300, 2×200)=300с
        secondsPerRemoteCall = 2;
        List<String> refs = refList(200);

        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> resolver.resolveBaseShas(PROJECT_ID, refs, LOG_SCOPE_ID));

        Assertions.assertTrue(ex.getMessage().contains("budget of 300s exhausted"), ex.getMessage());
    }

    @Test
    void perRefTimeoutClampedByRemainingBudget() throws Exception {
        secondsPerRemoteCall = 50;

        resolver.resolveBaseShas(PROJECT_ID, List.of("main", "dev"), LOG_SCOPE_ID);

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> captor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.verify(processExecutionPort, Mockito.times(2)).execute(captor.capture());
        Assertions.assertEquals(30, captor.getAllValues().getFirst().timeoutSeconds());
        Assertions.assertEquals(10, captor.getAllValues().get(1).timeoutSeconds());
    }

    private static List<String> refList(int count) {
        return java.util.stream.IntStream.range(0, count).mapToObj(index -> "branch-" + index).toList();
    }

    private static String sha(String ref) {
        return String.format("%040x", (long) ref.hashCode() & 0xFFFFFFFFL);
    }

    private static final class FakeClock implements ClockPort {
        private Instant now = Instant.parse("2026-09-12T10:00:00Z");

        void advanceSeconds(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override
        public Instant now() {
            return now;
        }
    }
}
