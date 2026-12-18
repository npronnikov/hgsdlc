package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.analytics.AnalyticsErrorProperties;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.application.publication.port.out.*;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.GateCommitIdentityMode;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class RunPublishServiceGitHistoryIntegrationTest {
    @TempDir Path tempDir;

    @Test
    void dirtyWorktreeKeepsEarlierCommitsAndAddsOneCommit() throws Exception {
        Fixture fixture = fixture(true);
        Files.writeString(fixture.root.resolve("dirty.txt"), "pending\n");
        fixture.service.publishRun(fixture.run.getId());
        Assertions.assertEquals("3", git(fixture.root, "rev-list", "--count", "main..HEAD").trim());
        Assertions.assertEquals(fixture.commitB, git(fixture.root, "rev-parse", "HEAD~2").trim());
        Assertions.assertEquals(fixture.commitC, git(fixture.root, "rev-parse", "HEAD~1").trim());
        Assertions.assertEquals(List.of("fixture", "fixture@example.com", "fixture", "fixture@example.com"),
                git(fixture.root, "show", "-s", "--format=%an%n%ae%n%cn%n%ce", "HEAD")
                        .trim().lines().toList());
        Mockito.verify(fixture.pipeline).markPublishCommitSucceeded(fixture.run.getId(), "main",
                git(fixture.root, "rev-parse", "HEAD").trim());
    }

    @Test
    void cleanWorktreeKeepsHeadAndRetryDoesNotAddCommit() throws Exception {
        Fixture fixture = fixture(true);
        fixture.service.publishRun(fixture.run.getId());
        fixture.service.publishRun(fixture.run.getId());
        Assertions.assertEquals("2", git(fixture.root, "rev-list", "--count", "main..HEAD").trim());
        Assertions.assertEquals(fixture.commitC, git(fixture.root, "rev-parse", "HEAD").trim());
        // коммита этап нет: HEAD остаётся publish SHA только для статусов, событие об успехе не пишется
        Mockito.verify(fixture.pipeline, Mockito.times(2)).markPublishCommitSkipped(fixture.run.getId(), "nothing_to_commit");
        Mockito.verify(fixture.pipeline, Mockito.never())
                .markPublishCommitSucceeded(Mockito.any(), Mockito.any(), Mockito.any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = RunPublishMode.class, names = {"PR", "BRANCH", "DIRECT_PUSH"})
    void emptyResultSkipsRemotePublication(RunPublishMode mode) throws Exception {
        Fixture fixture = fixture(false);
        fixture.run.setPublishMode(mode);
        fixture.service.publishRun(fixture.run.getId());
        Mockito.verify(fixture.pipeline).markPublishCompleted(fixture.run.getId());
        Mockito.verify(fixture.repositoryStates).updatePublishState(fixture.run.getId(), "main",
                RunPublishStatus.SUCCEEDED, RunPublishStatus.SKIPPED, RunPublishStatus.SKIPPED,
                git(fixture.root, "rev-parse", "HEAD").trim(), null, null);
        Mockito.verify(fixture.sync, Mockito.never()).pushWorkBranch(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verifyNoInteractions(fixture.prService);
    }

    /**
     * Грязный submodule: `git status` считает дерево изменённым, но `git add -A` в суперпроекте
     * подготовить нечего — коммит упал бы с «no changes added to commit». Признак «есть что
     * коммитить» читается из индекса, поэтому проход штатный: HEAD переиспользуется как publish SHA.
     */
    @Test
    void dirtySubmoduleWithEmptyIndexIsTreatedAsCleanWorktree() throws Exception {
        Fixture fixture = fixture(true);
        Path inner = tempDir.resolve("inner-" + UUID.randomUUID());
        Files.createDirectories(inner);
        git(inner, "init", "-b", "main");
        git(inner, "config", "user.name", "fixture");
        git(inner, "config", "user.email", "fixture@example.com");
        Files.writeString(inner.resolve("inner.txt"), "inner\n");
        git(inner, "add", ".");
        git(inner, "commit", "-m", "inner");
        git(fixture.root, "-c", "protocol.file.allow=always", "submodule", "add", inner.toString(), "sub");
        git(fixture.root, "commit", "-m", "add submodule");
        String head = git(fixture.root, "rev-parse", "HEAD").trim();
        Files.writeString(fixture.root.resolve("sub").resolve("inner.txt"), "dirty inside submodule\n");
        Assertions.assertFalse(git(fixture.root, "status", "--porcelain").isBlank(),
                "submodule must look dirty to git status, otherwise the test proves nothing");

        fixture.service.publishRun(fixture.run.getId());

        Assertions.assertEquals(head, git(fixture.root, "rev-parse", "HEAD").trim());
        Mockito.verify(fixture.pipeline).markPublishCommitSkipped(fixture.run.getId(), "nothing_to_commit");
        Mockito.verify(fixture.pipeline, Mockito.never())
                .markPublishCommitSucceeded(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(fixture.pipeline, Mockito.never())
                .markPublishFailed(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    /**
     * Работу уже влили в target мёрдж-коммитом: SHA отличаются, но коммитов между base и head нет
     * и хост откажется открывать PR. Проверка на равенство SHA такой случай пропускала.
     */
    @Test
    void targetContainingHeadViaMergeCommitSkipsPublication() throws Exception {
        Fixture fixture = fixture(true);
        git(fixture.root, "checkout", "main");
        git(fixture.root, "merge", "--no-ff", "-m", "merge work", "work/test");
        git(fixture.root, "checkout", "work/test");
        Assertions.assertNotEquals(git(fixture.root, "rev-parse", "main").trim(), fixture.commitC);

        fixture.service.publishRun(fixture.run.getId());

        Mockito.verify(fixture.pipeline).markPublishCompleted(fixture.run.getId());
        Mockito.verify(fixture.repositoryStates).updatePublishState(fixture.run.getId(), "main",
                RunPublishStatus.SUCCEEDED, RunPublishStatus.SKIPPED, RunPublishStatus.SKIPPED,
                git(fixture.root, "rev-parse", "HEAD").trim(), null, null);
        Mockito.verifyNoInteractions(fixture.prService);
    }

    @Test
    void targetContainingHeadViaSquashMergeSkipsPublication() throws Exception {
        Fixture fixture = fixture(true);
        git(fixture.root, "checkout", "main");
        git(fixture.root, "merge", "--squash", "work/test");
        git(fixture.root, "commit", "-m", "squash work");
        git(fixture.root, "checkout", "work/test");

        fixture.service.publishRun(fixture.run.getId());

        Mockito.verify(fixture.pipeline).markPublishCompleted(fixture.run.getId());
        Mockito.verify(fixture.repositoryStates).updatePublishState(fixture.run.getId(), "main",
                RunPublishStatus.SUCCEEDED, RunPublishStatus.SKIPPED, RunPublishStatus.SKIPPED,
                git(fixture.root, "rev-parse", "HEAD").trim(), null, null);
        Mockito.verifyNoInteractions(fixture.prService);
    }

    /**
     * Повтор после сбоя push, когда голова ветки сдвинулась вручную: стадия commit не переигрывается
     * (она уже SUCCEEDED), но сохранённый publish SHA обязан стать фактическим HEAD — push отправляет
     * именно его.
     */
    @Test
    void retryAfterPushFailureRepublishesCurrentHeadSha() throws Exception {
        Fixture fixture = fixture(true);
        RunRepositoryEntity stored = RunRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .runId(fixture.run.getId())
                .alias("main")
                .repoUrl("https://example.com/repo.git")
                .targetBranch("main")
                .workBranch("work/test")
                .publishStatus(RunPublishStatus.SUCCEEDED)
                .pushStatus(RunPublishStatus.FAILED)
                .prStatus(RunPublishStatus.SKIPPED)
                .publishCommitSha(fixture.commitB)
                .build();
        Mockito.when(fixture.repositoryStates.findByRunIdAndAlias(fixture.run.getId(), "main"))
                .thenReturn(Optional.of(stored));

        fixture.service.publishRun(fixture.run.getId());

        Mockito.verify(fixture.repositoryStates).updatePublishState(fixture.run.getId(), "main",
                RunPublishStatus.SUCCEEDED, RunPublishStatus.FAILED, RunPublishStatus.SKIPPED,
                fixture.commitC, null, null);
        Mockito.verify(fixture.pipeline).markPublishCommitSucceeded(fixture.run.getId(), "main", fixture.commitC);
    }

    @Test
    void revertedWorkSkipsPublication() throws Exception {
        Fixture fixture = fixture(true);
        git(fixture.root, "revert", "--no-edit", "main..HEAD");
        fixture.service.publishRun(fixture.run.getId());
        Mockito.verify(fixture.pipeline).markPublishCompleted(fixture.run.getId());
        Mockito.verifyNoInteractions(fixture.prService);
    }

    @Test
    void unresolvedTargetFailsPublication() throws Exception {
        Fixture fixture = fixture(false);
        git(fixture.root, "branch", "-d", "main");
        fixture.service.publishRun(fixture.run.getId());
        Mockito.verify(fixture.pipeline).markPublishFailed(Mockito.eq(fixture.run.getId()), Mockito.eq("commit"),
                Mockito.eq("PUBLISH_TARGET_UNKNOWN"), Mockito.anyString());
        Mockito.verifyNoInteractions(fixture.prService);
    }

    @Test
    void mixedRunReusesPreviouslyPublishedPrAfterHeadAdvances() throws Exception {
        Fixture changed = fixture(true);
        Fixture empty = fixture(false);
        UUID runId = changed.run.getId();
        RunRepositoryWorkspace skipped = new RunRepositoryWorkspace(runId, "docs", empty.root,
                "https://example.com/docs.git", "main", "work/test", git(empty.root, "rev-parse", "HEAD").trim());
        Mockito.when(changed.workspaces.repositoriesForRun(changed.run)).thenReturn(List.of(skipped, changed.repository));
        String url = "https://example.com/pr/7";
        RunRepositoryEntity stored = RunRepositoryEntity.builder().runId(runId).alias("main")
                .publishStatus(RunPublishStatus.SUCCEEDED).pushStatus(RunPublishStatus.SUCCEEDED)
                .prStatus(RunPublishStatus.SUCCEEDED).publishCommitSha(changed.commitB).prUrl(url).prNumber(7).build();
        Mockito.when(changed.repositoryStates.findByRunIdAndAlias(runId, "main")).thenReturn(Optional.of(stored));

        stubPrState(changed, url, 7, new PrState(false, false, null));
        changed.service.publishRun(runId);

        Mockito.verify(changed.sync).pushWorkBranch(changed.run, changed.repository, "origin");
        Mockito.verify(changed.sync, Mockito.never()).pushWorkBranch(changed.run, skipped, "origin");
        Mockito.verify(changed.prService, Mockito.never()).createOrFindPullRequest(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(changed.pipeline).markPublishCommitSucceeded(runId, "main", changed.commitC);
        Mockito.verify(changed.pipeline).markPublishPushSucceeded(runId, List.of("main"));
        Mockito.verify(changed.pipeline).markPublishPrSucceeded(runId, "main", url, 7);
        Mockito.verify(changed.pipeline).markPublishAwaitingMerge(runId);
    }

    @Test
    void emptyResultOnRetryKeepsTrackingExistingPr() throws Exception {
        Fixture fixture = fixture(false);
        UUID runId = fixture.run.getId();
        String url = "https://example.com/pr/7";
        String head = git(fixture.root, "rev-parse", "HEAD").trim();
        RunRepositoryEntity stored = RunRepositoryEntity.builder().runId(runId).alias("main")
                .publishStatus(RunPublishStatus.SUCCEEDED).publishCommitSha(head).prUrl(url).prNumber(7).build();
        Mockito.when(fixture.repositoryStates.findByRunIdAndAlias(runId, "main")).thenReturn(Optional.of(stored));

        fixture.service.publishRun(runId);

        Mockito.verify(fixture.repositoryStates).updatePublishState(runId, "main", RunPublishStatus.SUCCEEDED,
                RunPublishStatus.SKIPPED, RunPublishStatus.SUCCEEDED, head, url, 7);
        Mockito.verify(fixture.sync, Mockito.never()).pushWorkBranch(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(fixture.pipeline).markPublishPrSucceeded(runId, "main", url, 7);
        Mockito.verify(fixture.pipeline).markPublishAwaitingMerge(runId);
    }

    @Test
    void retryAfterSquashRecreatesOnlyRejectedPrWhenTargetAdvanced() throws Exception {
        Fixture a = fixture(true);
        Fixture b = fixture(true);
        UUID runId = a.run.getId();
        a.run.setStatus(RunStatus.PUBLISH_FAILED);
        RunRepositoryWorkspace second = new RunRepositoryWorkspace(runId, "docs", b.root,
                "https://example.com/docs.git", "main", "work/test", b.repository.baseHeadSha());
        Mockito.when(a.workspaces.repositoriesForRun(a.run)).thenReturn(List.of(a.repository, second));
        squashAndAdvanceTarget(a);
        storedPr(a, "main", a.commitC, 7, new PrState(true, true, null));
        storedPr(a, "docs", b.commitC, 8, new PrState(false, true, null));

        a.service.publishRun(runId);

        Mockito.verify(a.sync, Mockito.never()).pushWorkBranch(a.run, a.repository, "origin");
        Mockito.verify(a.sync).pushWorkBranch(a.run, second, "origin");
        Mockito.verify(a.prService).createOrFindPullRequest(Mockito.any(), Mockito.eq(second.repoUrl()), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(a.prService, Mockito.never()).createOrFindPullRequest(Mockito.any(), Mockito.eq(a.repository.repoUrl()),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(a.pipeline).appendPublishAuditEvent(runId, "publish_stale_pr_recreated",
                Map.of("stale_pr_url", "https://example.com/pr/8"));
        Mockito.verify(a.pipeline, Mockito.never()).appendPublishAuditEvent(runId, "publish_stale_pr_recreated",
                Map.of("stale_pr_url", "https://example.com/pr/7"));
        Mockito.verify(a.pipeline).markPublishPushSucceeded(runId, List.of("docs"));
        Mockito.verify(a.pipeline).markPublishPrSucceeded(runId, "docs", "https://example.com/pr/1", 1);
        Mockito.verify(a.pipeline).markPublishAwaitingMerge(runId);
    }

    @Test
    void pullRequestCallCarriesTheRunItsProjectAndTheProvidersName() throws Exception {
        Fixture f = fixture(true);

        f.service.publishRun(f.run.getId());

        Mockito.verify(f.prService).createOrFindPullRequest(
                Mockito.eq(new ScmPrService.CallScope(f.run.getId(), f.run.getProjectId(), "Project SCM")),
                Mockito.eq(f.repository.repoUrl()), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void newWorkAfterMergedPrGetsANewPr() throws Exception {
        Fixture f = fixture(true);
        squashAndAdvanceTarget(f);
        storedPr(f, "main", f.commitC, 7, new PrState(true, true, null));
        Files.writeString(f.root.resolve("extra.txt"), "new work");
        git(f.root, "add", ".");
        git(f.root, "commit", "-m", "new work");

        f.service.publishRun(f.run.getId());

        Mockito.verify(f.sync).pushWorkBranch(f.run, f.repository, "origin");
        Mockito.verify(f.pipeline).markPublishPrSucceeded(f.run.getId(), "main", "https://example.com/pr/1", 1);
        Mockito.verify(f.pipeline, Mockito.never()).appendPublishAuditEvent(Mockito.any(),
                Mockito.eq("publish_stale_pr_recreated"), Mockito.any());
    }

    @Test
    void retryWithUnreadableHeadCanPublishAfterGitRecovers() throws Exception {
        Fixture f = fixture(true);
        storedPr(f, "main", f.commitC, 7, new PrState(false, false, null));
        git(f.root, "update-ref", "-d", "refs/heads/work/test");

        f.service.publishRun(f.run.getId());

        Mockito.verify(f.pipeline).markPublishFailed(Mockito.eq(f.run.getId()), Mockito.eq("commit"),
                Mockito.eq("FINAL_COMMIT_SHA_MISSING"), Mockito.anyString());
        Mockito.verify(f.sync, Mockito.never()).pushWorkBranch(Mockito.any(), Mockito.any(), Mockito.any());
        git(f.root, "update-ref", "refs/heads/work/test", f.commitC);
        f.service.publishRun(f.run.getId());
        Mockito.verify(f.pipeline).markPublishPrSucceeded(f.run.getId(), "main", "https://example.com/pr/7", 7);
    }

    @Test
    void targetOnlyCommitDoesNotMakeAnEmptyWorkBranchPublishable() throws Exception {
        Fixture f = fixture(false);
        git(f.root, "checkout", "main");
        Files.writeString(f.root.resolve("target-only.txt"), "target only");
        git(f.root, "add", ".");
        git(f.root, "commit", "-m", "advance target");
        git(f.root, "checkout", "work/test");

        f.service.publishRun(f.run.getId());

        Mockito.verify(f.pipeline).markPublishCompleted(f.run.getId());
        Mockito.verify(f.sync, Mockito.never()).pushWorkBranch(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verifyNoInteractions(f.prService);
    }

    @Test
    void unavailablePrStateKeepsPreviousShaWhenHeadAdvanced() throws Exception {
        Fixture f = fixture(true);
        UUID id = f.run.getId();
        String url = "https://example.com/pr/7";
        storedPr(f, "main", f.commitB, 7, new PrState(false, false, null));
        Mockito.when(f.prService.fetchPrState(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any())).thenThrow(new IOException("SCM unavailable"));

        f.service.publishRun(id);

        Mockito.verify(f.pipeline).markPublishFailed(Mockito.eq(id), Mockito.eq("create_pr"),
                Mockito.eq("PR_STATE_UNAVAILABLE"), Mockito.anyString());
        Mockito.verify(f.repositoryStates, Mockito.never()).updatePublishState(Mockito.eq(id), Mockito.eq("main"),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.eq(f.commitC), Mockito.eq(url), Mockito.eq(7));
        Mockito.verify(f.sync, Mockito.never()).pushWorkBranch(Mockito.any(), Mockito.any(), Mockito.any());
    }

    private void squashAndAdvanceTarget(Fixture f) throws Exception {
        git(f.root, "checkout", "main");
        git(f.root, "merge", "--squash", "work/test");
        git(f.root, "commit", "-m", "squash work");
        Files.writeString(f.root.resolve("unrelated.txt"), "target only");
        git(f.root, "add", ".");
        git(f.root, "commit", "-m", "advance target");
        git(f.root, "checkout", "work/test");
    }

    private void storedPr(Fixture f, String alias, String sha, int number, PrState state) throws Exception {
        String url = "https://example.com/pr/" + number;
        RunRepositoryEntity row = RunRepositoryEntity.builder().runId(f.run.getId()).alias(alias)
                .publishStatus(RunPublishStatus.SUCCEEDED).pushStatus(RunPublishStatus.SUCCEEDED)
                .prStatus(state.closed() && !state.merged() ? RunPublishStatus.FAILED : RunPublishStatus.SUCCEEDED)
                .publishCommitSha(sha).prUrl(url).prNumber(number).build();
        Mockito.when(f.repositoryStates.findByRunIdAndAlias(f.run.getId(), alias)).thenReturn(Optional.of(row));
        stubPrState(f, url, number, state);
    }

    private void stubPrState(Fixture f, String url, int number, PrState state) throws Exception {
        PrCoordinates coordinates = new PrCoordinates("owner", "repo", number);
        Mockito.when(f.prService.parsePrUrl(url)).thenReturn(coordinates);
        Mockito.when(f.prService.fetchPrState(Mockito.eq(coordinates), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any())).thenReturn(state);
    }

    private Fixture fixture(boolean addWorkCommits) throws Exception {
        Path root = tempDir.resolve(UUID.randomUUID().toString());
        Files.createDirectories(root);
        git(root, "init", "-b", "main");
        git(root, "config", "user.name", "fixture");
        git(root, "config", "user.email", "fixture@example.com");
        Files.writeString(root.resolve("initial.txt"), "A\n");
        git(root, "add", "."); git(root, "commit", "-m", "A");
        git(root, "checkout", "-b", "work/test");
        String b = null;
        String c = null;
        if (addWorkCommits) {
            Files.writeString(root.resolve("b.txt"), "B\n");
            git(root, "add", "."); git(root, "commit", "-m", "B");
            b = git(root, "rev-parse", "HEAD").trim();
            Files.writeString(root.resolve("c.txt"), "C\n");
            git(root, "add", "."); git(root, "commit", "-m", "C");
            c = git(root, "rev-parse", "HEAD").trim();
        }
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).projectId(projectId)
                .status(RunStatus.WAITING_PUBLISH).publishMode(RunPublishMode.PR)
                .targetBranch("main").workBranch("work/test").flowCanonicalName("flow@1.0")
                .featureRequest("feature").createdBy("tester").workspaceRoot(root.toString()).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(runId, "main", root,
                "https://example.com/repo.git", "main", "work/test", git(root, "rev-parse", "main").trim());
        ExecutionRunRepository runs = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runs.findById(runId)).thenReturn(Optional.of(run));
        ProjectRepository projects = Mockito.mock(ProjectRepository.class);
        Project project = Project.builder().id(projectId).scmProviderId(UUID.randomUUID()).name("fixture")
                .gateCommitIdentityMode(GateCommitIdentityMode.PLATFORM_USER).build();
        Mockito.when(projects.findById(projectId)).thenReturn(Optional.of(project));
        ScmProviderConfig provider = new ScmProviderConfig();
        provider.setName("Project SCM");
        provider.setUsername("bot"); provider.setApiToken("token");
        ScmProviderConfigReader configs = Mockito.mock(ScmProviderConfigReader.class);
        Mockito.when(configs.getRequired(Mockito.any())).thenReturn(provider);
        ScmProviderRegistry registry = Mockito.mock(ScmProviderRegistry.class);
        Mockito.when(registry.normalizeScmProvider(Mockito.any())).thenReturn("GITHUB");
        Mockito.when(registry.normalizeScmApiBaseUrl(Mockito.any(), Mockito.any())).thenReturn("https://api.example.com");
        ScmPrService prService = Mockito.mock(ScmPrService.class);
        Mockito.when(prService.createOrFindPullRequest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(new PrResult("https://example.com/pr/1", 1));
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(paths.resolveRunWorkspaceRoot(run)).thenReturn(root);
        Mockito.when(paths.resolveRunScopeRoot(root)).thenReturn(root.resolve(".hgsdlc"));
        Mockito.when(paths.resolveProjectRoot(run)).thenReturn(root);
        RunRepositoryWorkspaceService workspaces = Mockito.mock(RunRepositoryWorkspaceService.class);
        Mockito.when(workspaces.repositoriesForRun(run)).thenReturn(List.of(repository));
        ProjectPublicationTemplateService templates = Mockito.mock(ProjectPublicationTemplateService.class);
        Mockito.when(templates.resolveEffectiveTemplates(projectId)).thenReturn(new ProjectPublicationTemplatesResult(
                projectId, "publish", "PR title", "PR body", "approval", "takeover", false, false, false, false, false));
        StepContextResolver context = Mockito.mock(StepContextResolver.class);
        Mockito.when(context.resolve(Mockito.any(), Mockito.any())).thenReturn(Map.of("run", Map.of("id", runId.toString())));
        PublishPipelineTxService pipeline = Mockito.mock(PublishPipelineTxService.class);
        RunRepositoryRepository repositoryStates = Mockito.mock(RunRepositoryRepository.class);
        RunBranchSyncService sync = Mockito.mock(RunBranchSyncService.class);
        RunPublishService service = new RunPublishService(runs, projects, pipeline,
                new DefaultProcessExecutionAdapter(runs), gitProperties(30), Runnable::run,
                registry, prService, paths, sync, workspaces,
                repositoryStates, new WorkspaceFs(new DefaultWorkspaceAdapter()),
                templates, context, new ObjectMapper(), new InstructionTemplateRenderer(),
                Mockito.mock(ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort.class),
                configs, new RunWorkflowLockService());
        return new Fixture(root, run, service, pipeline, prService, repositoryStates, sync, workspaces, repository, b, c);
    }

    private String git(Path root, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) throw new IOException(String.join(" ", command) + ": " + output);
        return output;
    }

    private record Fixture(Path root, RunEntity run, RunPublishService service,
                           PublishPipelineTxService pipeline, ScmPrService prService,
                           RunRepositoryRepository repositoryStates,
                           RunBranchSyncService sync, RunRepositoryWorkspaceService workspaces,
                           RunRepositoryWorkspace repository, String commitB, String commitC) {}

    private static GitOperationProperties gitProperties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }
}
