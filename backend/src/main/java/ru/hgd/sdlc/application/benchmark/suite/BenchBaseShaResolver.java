package ru.hgd.sdlc.application.benchmark.suite;

import org.springframework.stereotype.Service;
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
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Резолвит head base_ref задачи ls-remote'ом без воркспейса (пин базы на старте эксперимента).
 * Single-repo-проекты; логи в &lt;workspace&gt;/bench-suite-logs/&lt;suiteId&gt;/base-pin-N.{stdout,stderr}.log.
 */
@Service
public class BenchBaseShaResolver {

    private static final Pattern SHA_PATTERN = Pattern.compile("^[0-9a-f]{40}$");
    // жёсткие лимиты: старт сюита — синхронный HTTP-запрос, дропающий пакеты хост не должен
    // вешать servlet-thread на ai_timeout (900с) × N разных base_ref
    private static final int RESOLVE_TIMEOUT_SECONDS = 30;
    private static final int RESOLVE_MIN_TOTAL_BUDGET_SECONDS = 60;
    private static final int RESOLVE_MAX_TOTAL_BUDGET_SECONDS = 300;
    private static final long RESOLVE_SECONDS_PER_REF = 2;
    private static final String LOG_DIR_NAME = "bench-suite-logs";

    private final ProjectRepository projectRepository;
    private final ProjectRepositoryRefRepository projectRepositoryRefRepository;
    private final ScmProviderConfigService scmProviderConfigService;
    private final ScmGitAuthService scmGitAuthService;
    private final ProcessExecutionPort processExecutionPort;
    private final SettingsService settingsService;
    private final WorkspaceFs workspaceFs;
    private final ClockPort clockPort;

    public BenchBaseShaResolver(
            ProjectRepository projectRepository,
            ProjectRepositoryRefRepository projectRepositoryRefRepository,
            ScmProviderConfigService scmProviderConfigService,
            ScmGitAuthService scmGitAuthService,
            ProcessExecutionPort processExecutionPort,
            SettingsService settingsService,
            WorkspaceFs workspaceFs,
            ClockPort clockPort
    ) {
        this.projectRepository = projectRepository;
        this.projectRepositoryRefRepository = projectRepositoryRefRepository;
        this.scmProviderConfigService = scmProviderConfigService;
        this.scmGitAuthService = scmGitAuthService;
        this.processExecutionPort = processExecutionPort;
        this.settingsService = settingsService;
        this.workspaceFs = workspaceFs;
        this.clockPort = clockPort;
    }

    /** Агрегатный бюджет растёт с числом base_ref (валидатор пускает до 200 задач), потолок 300с. */
    static int totalBudgetSeconds(int refCount) {
        long scaled = Math.max(RESOLVE_MIN_TOTAL_BUDGET_SECONDS, RESOLVE_SECONDS_PER_REF * refCount);
        return (int) Math.min(RESOLVE_MAX_TOTAL_BUDGET_SECONDS, scaled);
    }

    public Map<String, String> resolveBaseShas(UUID projectId, Collection<String> baseRefs, UUID logScopeId) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new ValidationException("project not found: " + projectId));
        List<ProjectRepositoryEntity> repositories =
                projectRepositoryRefRepository.findByProjectIdOrderByAliasAsc(projectId);
        if (repositories.size() != 1) {
            throw new ValidationException("bench suite requires a single-repository project: " + projectId
                    + " (repositories found: " + repositories.size() + ")");
        }
        ProjectRepositoryEntity repository = repositories.getFirst();
        ScmProviderConfig provider = project.getScmProviderId() == null
                ? null
                : scmProviderConfigService.getRequired(project.getScmProviderId());
        Path logDir = Path.of(settingsService.getWorkspaceRoot()).resolve(LOG_DIR_NAME).resolve(logScopeId.toString());
        workspaceFs.createDirectories(logDir);
        Map<String, String> resolved = new LinkedHashMap<>();
        int budgetSeconds = totalBudgetSeconds(baseRefs.size());
        Instant deadline = clockPort.now().plusSeconds(budgetSeconds);
        int index = 0;
        for (String baseRef : baseRefs) {
            long remainingSeconds = Duration.between(clockPort.now(), deadline).getSeconds();
            if (remainingSeconds < 1) {
                throw new ValidationException("base_ref resolution budget of "
                        + budgetSeconds + "s exhausted: failed to resolve base_ref '"
                        + baseRef + "' of " + repository.getRepoUrl());
            }
            resolved.put(baseRef, resolveHead(repository, provider, baseRef, logDir, index++,
                    (int) Math.min(RESOLVE_TIMEOUT_SECONDS, remainingSeconds)));
        }
        return resolved;
    }

    private String resolveHead(
            ProjectRepositoryEntity repository,
            ScmProviderConfig provider,
            String baseRef,
            Path logDir,
            int index,
            int timeoutSeconds
    ) {
        List<String> command = List.of("git", "ls-remote", repository.getRepoUrl(), baseRef);
        if (provider != null) {
            command = scmGitAuthService.applyHttpAuth(command, repository.getRepoUrl(), provider);
        }
        ProcessExecutionPort.ProcessExecutionResult result;
        try {
            result = processExecutionPort.execute(new ProcessExecutionPort.ProcessExecutionRequest(
                    null,
                    command,
                    Path.of(settingsService.getWorkspaceRoot()),
                    Map.of(),
                    timeoutSeconds,
                    logDir.resolve("base-pin-" + index + ".stdout.log"),
                    logDir.resolve("base-pin-" + index + ".stderr.log"),
                    false));
        } catch (IOException ex) {
            throw new ValidationException("failed to resolve base_ref '" + baseRef + "' of "
                    + repository.getRepoUrl() + ": " + ex.getMessage());
        }
        String sha = result.exitCode() == 0 ? extractHead(result.stdout(), baseRef) : null;
        if (sha == null) {
            throw new ValidationException("failed to resolve base_ref '" + baseRef + "' of "
                    + repository.getRepoUrl() + " (exit=" + result.exitCode() + ")");
        }
        return sha;
    }

    // только точное совпадение refs/heads/<base_ref>: tail-matching молча пинял базу
    // сюита на первый попавшийся ref (refs/tags/*, refs/remotes/*) при переименованной ветке
    private static String extractHead(String stdout, String baseRef) {
        if (stdout == null || stdout.isBlank()) {
            return null;
        }
        for (String line : stdout.split("\n")) {
            int tab = line.indexOf('\t');
            if (tab <= 0) {
                continue;
            }
            String sha = line.substring(0, tab).trim();
            if (!SHA_PATTERN.matcher(sha).matches()) {
                continue;
            }
            if (line.substring(tab + 1).trim().equals("refs/heads/" + baseRef)) {
                return sha;
            }
        }
        return null;
    }
}
