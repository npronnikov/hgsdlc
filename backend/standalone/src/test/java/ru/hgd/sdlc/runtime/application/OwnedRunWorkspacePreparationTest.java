package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSection;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.WorkBranchService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.domain.project.Project;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.execution.OwnedRunWorkspaceTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation;
import ru.hgd.sdlc.application.execution.service.RunUserFileService;
import ru.hgd.sdlc.application.execution.support.NodeFailureException;
import ru.hgd.sdlc.application.execution.support.RunCheckoutPlan;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceManifest;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class OwnedRunWorkspacePreparationTest {
    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode", "codex", "claude"})
    void ownedManifestIncludesSelectedAgentSettings(String agent, @TempDir Path root) throws Exception {
        var run = RunEntity.builder().id(UUID.randomUUID()).projectId(UUID.randomUUID()).status(RunStatus.CREATED)
                .workspaceRoot(root.toString()).flowSnapshotJson("{\"coding_agent\":\"" + agent + "\"}").build();
        var work = new RunWork(run.getId(), "worker", UUID.randomUUID(), 0, "draft", null);
        var plan = new RunCheckoutPlan(1, run.getId(), "worker", Map.of());
        var settings = mock(AgentWorkspaceSettings.class);
        when(settings.isRuntimeAgentSettingsJsonEnabled(agent)).thenReturn(true);
        when(settings.getRuntimeAgentSettingsJson(agent)).thenReturn("{\"model\":\"runtime\"}");
        var projects = mock(ProjectRepository.class);
        when(projects.findById(run.getProjectId())).thenReturn(Optional.of(Project.builder().id(run.getProjectId()).build()));
        var workspace = new DefaultWorkspaceAdapter();
        var fs = new WorkspaceFs(workspace);
        var json = new ObjectMapper();
        var bootstrap = new RunWorkspaceBootstrap(mock(WorkBranchService.class), settings, fs, workspace,
                projects, mock(AuditTxService.class), new JsonPayloads(json), json, new RunWorkspacePaths(root::toString, fs),
                mock(RunRepositoryWorkspaceService.class), mock(RunRepositoryRepository.class), new RepositoryRulesBootstrapSection());
        var manifest = bootstrap.completeOwnedWorkspace(work, run, plan, List.of());
        Path relative = Path.of("." + agent, "settings.json");
        assertTrue(manifest.fileHashes().containsKey(relative.toString()));
        org.junit.jupiter.api.Assertions.assertEquals("{\"model\":\"runtime\"}", java.nio.file.Files.readString(root.resolve(relative)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ownerPreparesOrFailsWorkspaceWithoutRunningCleanup(boolean diskFull) {
        var owner = new Identity("worker-1", UUID.randomUUID());
        var run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.CREATED).currentNodeId("draft").build();
        var work = new RunWork(run.getId(), owner.workerId(), owner.incarnationId(), 0, "draft", null);
        var queue = mock(RunWorkerQueueRepository.class);
        var runs = mock(ExecutionRunRepository.class);
        var inputs = mock(OwnedRunCreationRepository.class);
        var files = mock(RunUserFileService.class);
        var paths = mock(RunWorkspacePaths.class);
        var bootstrap = mock(RunWorkspaceBootstrap.class);
        var state = mock(OwnedRunWorkspaceTxService.class);
        var plan = new RunCheckoutPlan(1, run.getId(), owner.workerId(), Map.of("main", "a".repeat(40)));
        var manifest = new RunWorkspaceManifest(1, plan, List.of(), Map.of());
        when(queue.findOwnedRun(owner, run.getId())).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(work, RunStatus.CREATED)));
        when(runs.findById(run.getId())).thenReturn(Optional.of(run));
        when(inputs.findLaunchInputs(run.getId())).thenReturn(List.of());
        when(paths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/test-workspace", run.getId().toString()));
        when(files.materializeRunInputs(any(), eq(List.of()))).thenReturn(List.of());
        when(bootstrap.prepareCheckoutPlan(work, run)).thenReturn(plan);
        when(bootstrap.completeOwnedWorkspace(work, run, plan, List.of())).thenReturn(manifest);
        when(state.publishWorkspaceReady(work, manifest)).thenReturn(true);
        if (diskFull) {
            doThrow(new NodeFailureException("CHECKOUT_FAILED", "No space left on device"))
                    .when(bootstrap).checkoutFromPlan(work, run, plan);
        }
        var preparation = new OwnedRunWorkspacePreparation(queue, runs, inputs, new RunUserFilePreparation(),
                files, paths, bootstrap, state);

        if (diskFull) {
            assertFalse(preparation.prepare(work));
            verify(bootstrap, times(3)).checkoutFromPlan(work, run, plan);
            verify(state).failOwnedWorkspacePreparation(work, "CHECKOUT_FAILED", "No space left on device");
            verify(state, never()).publishWorkspaceReady(any(), any());
        } else {
            assertTrue(preparation.prepare(work));
            var operations = inOrder(bootstrap, state);
            operations.verify(bootstrap).checkoutFromPlan(work, run, plan);
            operations.verify(state).publishWorkspaceReady(work, manifest);
        }
        verify(runs).findById(run.getId());
        verifyNoMoreInteractions(runs);
    }
}
