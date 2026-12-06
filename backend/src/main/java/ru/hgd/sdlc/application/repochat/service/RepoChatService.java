package ru.hgd.sdlc.application.repochat.service;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.repochat.port.out.RepoChatAgentPort;
import ru.hgd.sdlc.application.repochat.port.out.RepoChatMessageRepository;
import ru.hgd.sdlc.application.repochat.port.out.RepoChatRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatMessageEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Жизненный цикл чата по репозиторию: создание с асинхронной подготовкой песочницы, доступ
 * владельца, изменения и патч, удаление. Публикации в git здесь нет.
 */
@Slf4j
@Service
public class RepoChatService {
    static final int LIST_LIMIT = 100;
    private static final int TITLE_MAX = 200;
    private static final int SEARCH_MAX = 200;
    private static final int BRANCH_MAX = 255;
    /** Одновременных клонирований; остальные ждут в очереди. */
    static final int PREPARE_THREADS = 4;
    /** Подготовок в очереди сверх идущих; при переполнении чат сразу уходит в FAILED. */
    static final int PREPARE_QUEUE = 64;

    private final RepoChatRepository chats;
    private final RepoChatMessageRepository messages;
    private final AuthorizationService authorizationService;
    private final ProjectRepositoryRefRepository projectRepositories;
    private final ScmProviderConfigService scmProviderConfigService;
    private final ScmGitAuthService scmGitAuthService;
    private final RepoChatGitService git;
    private final RepoChatWorkspacePaths paths;
    private final RepoChatAgentPort agentPort;
    // Свой ограниченный пул: git clone идёт минутами и не должен занимать общий executor рантайма
    private final ExecutorService prepareExecutor = newPrepareExecutor();

    public RepoChatService(
            RepoChatRepository chats,
            RepoChatMessageRepository messages,
            AuthorizationService authorizationService,
            ProjectRepositoryRefRepository projectRepositories,
            ScmProviderConfigService scmProviderConfigService,
            ScmGitAuthService scmGitAuthService,
            RepoChatGitService git,
            RepoChatWorkspacePaths paths,
            RepoChatAgentPort agentPort
    ) {
        this.chats = chats;
        this.messages = messages;
        this.authorizationService = authorizationService;
        this.projectRepositories = projectRepositories;
        this.scmProviderConfigService = scmProviderConfigService;
        this.scmGitAuthService = scmGitAuthService;
        this.git = git;
        this.paths = paths;
        this.agentPort = agentPort;
    }

    @PreDestroy
    void shutdown() {
        prepareExecutor.shutdownNow();
    }

    private static ExecutorService newPrepareExecutor() {
        AtomicInteger counter = new AtomicInteger();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                PREPARE_THREADS, PREPARE_THREADS, 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(PREPARE_QUEUE),
                runnable -> {
                    Thread thread = new Thread(runnable, "repo-chat-prepare-" + counter.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    Preparation createPreparing(User user, UUID projectId, String repositoryAlias, String baseBranch, String title) {
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        Project project = authorizationService.requireLaunchFromRunConsole(projectId, user);
        ProjectRepositoryEntity repository = resolveRepository(projectId, repositoryAlias);
        ScmProviderConfig provider = resolveProvider(project);
        String repoUrl = TextUtil.trimToNull(repository.getRepoUrl());
        if (repoUrl == null) {
            throw new ValidationException("Repository URL is empty for alias: " + repository.getAlias());
        }
        if (scmGitAuthService.isHttpRepoUrl(repoUrl)) {
            scmGitAuthService.validateGitCredentials(repoUrl, provider);
        }
        String branch = TextUtil.trimToNull(baseBranch);
        if (branch == null) {
            branch = pickDefaultBranch(TextUtil.trimToNull(repository.getDefaultBranch()),
                    git.listRemoteBranches(repoUrl, provider));
        }
        if (!isValidBranchName(branch)) {
            throw new ValidationException("Invalid base branch: " + branch);
        }
        // без корня рабочих каталогов подготовка не сможет начаться: отказываем сразу, а не после сохранения
        paths.chatsRoot();
        Instant now = Instant.now();
        RepoChatEntity chat = chats.save(RepoChatEntity.builder()
                .id(UUID.randomUUID())
                .ownerUserId(user.getId())
                .projectId(projectId)
                .repositoryAlias(repository.getAlias())
                .repoUrl(repoUrl)
                .baseBranch(branch)
                .status(RepoChatStatus.PREPARING)
                .title(normalizeTitle(title))
                .createdAt(now)
                .updatedAt(now)
                .build());
        return new Preparation(chat, provider);
    }

    record Preparation(RepoChatEntity chat, ScmProviderConfig provider) {}

    CompletableFuture<Boolean> prepareAsync(Preparation preparation) {
        RepoChatEntity chat = preparation.chat();
        try {
            return CompletableFuture.supplyAsync(() -> prepare(chat.getId(), preparation.provider()), prepareExecutor);
        } catch (RuntimeException ex) {
            log.warn("repo chat {} preparation was not scheduled: {}", chat.getId(), ex.getMessage());
            markPreparationFailed(chat, "Working copy preparation could not be started");
            return CompletableFuture.completedFuture(false);
        }
    }

    /**
     * Переводит в FAILED чаты, оставшиеся в PREPARING без идущей подготовки. Подготовка живёт
     * только в памяти процесса, поэтому после рестарта сервиса её некому завершить. Вызывается
     * на старте приложения: как и ходы чатов, рассчитано на один экземпляр backend.
     */
    public int failInterruptedPreparations() {
        List<RepoChatEntity> stuck = chats.findActiveIdleBefore(List.of(RepoChatStatus.PREPARING), Instant.now());
        for (RepoChatEntity chat : stuck) {
            markPreparationFailed(chat, "Working copy preparation was interrupted by a service restart");
            try {
                deleteQuietly(paths.chatRoot(chat.getId()));
            } catch (RuntimeException ex) {
                // корень рабочих каталогов не настроен: недоклонированную копию уберёт очистка
                log.debug("repo chat {} partial sandbox cleanup skipped: {}", chat.getId(), ex.getMessage());
            }
        }
        return stuck.size();
    }

    private RepoChatEntity markPreparationFailed(RepoChatEntity chat, String reason) {
        Instant now = Instant.now();
        if (chats.transition(chat.getId(), RepoChatStatus.PREPARING, RepoChatStatus.FAILED, null, reason, now) == 1) {
            chat.setStatus(RepoChatStatus.FAILED);
            chat.setErrorMessage(reason);
            chat.setUpdatedAt(now);
        }
        return chat;
    }

    /** Клонирует рабочую копию; итог — READY с базовым коммитом или FAILED с причиной без секретов. */
    boolean prepare(UUID chatId, ScmProviderConfig provider) {
        RepoChatEntity chat = chats.findActiveById(chatId).orElse(null);
        if (chat == null || chat.getStatus() != RepoChatStatus.PREPARING) {
            return false;
        }
        Path chatRoot = null;
        String baseSha = null;
        String error = null;
        try {
            // пути вычисляются внутри try: ошибка настройки (нет workspace root) должна перевести
            // чат в FAILED, а не оставить его в PREPARING
            chatRoot = paths.chatRoot(chatId);
            Path repoRoot = paths.repositoryRoot(chatId, chat.getRepositoryAlias());
            Files.createDirectories(paths.serviceDir(chatId));
            baseSha = git.cloneRepository(repoRoot, paths.serviceDir(chatId), chat.getRepoUrl(),
                    chat.getBaseBranch(), provider, excludedPaths());
        } catch (Exception ex) {
            log.warn("repo chat {} preparation failed: {}", chatId, ex.getMessage());
            deleteQuietly(chatRoot);
            error = TextUtil.truncate(
                    ex instanceof ValidationException ? ex.getMessage() : "Working copy preparation failed", 2000);
        }
        // условный переход: чат могли удалить или закрыть, пока шёл clone — тогда песочница не нужна
        int updated = chats.transition(chatId, RepoChatStatus.PREPARING,
                error == null ? RepoChatStatus.READY : RepoChatStatus.FAILED, baseSha, error, Instant.now());
        if (updated == 0) {
            deleteQuietly(chatRoot);
        }
        return updated == 1 && error == null;
    }

    public List<RepoChatEntity> list(User user) {
        List<UUID> projectIds = authorizationService.listRunConsoleProjectIds(user);
        return projectIds.isEmpty() ? List.of() : chats.findActiveByOwner(user.getId(), projectIds, LIST_LIMIT);
    }

    /**
     * Ветка по умолчанию, когда пользователь не выбрал свою: ветка из проекта, если она есть в
     * удалённом репозитории (или remote не ответил); иначе HEAD remote — устаревшее значение в
     * проекте не должно ломать clone; последний запас — {@code main}.
     */
    static String pickDefaultBranch(String configured, RepoChatGitService.RemoteBranches remote) {
        if (configured != null && (remote.branches().isEmpty() || remote.branches().contains(configured))) {
            return configured;
        }
        if (remote.defaultBranch() != null) {
            return remote.defaultBranch();
        }
        return configured != null ? configured : "main";
    }

    /** Ветки репозитория проекта для выбора базовой ветки; пустой результат — ввод вручную. */
    public RepoChatGitService.RemoteBranches listBranches(User user, UUID projectId, String repositoryAlias) {
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        Project project = authorizationService.requireLaunchFromRunConsole(projectId, user);
        ProjectRepositoryEntity repository = resolveRepository(projectId, repositoryAlias);
        ScmProviderConfig provider = resolveProvider(project);
        String repoUrl = TextUtil.trimToNull(repository.getRepoUrl());
        RepoChatGitService.RemoteBranches remote = git.listRemoteBranches(repoUrl, provider);
        String configured = TextUtil.trimToNull(repository.getDefaultBranch());
        return new RepoChatGitService.RemoteBranches(pickDefaultBranch(configured, remote), remote.branches());
    }

    /** Id чатов пользователя, в сообщениях которых встречается {@code query}. */
    public List<RepoChatEntity> searchChats(User user, String query) {
        String needle = query == null ? "" : query.trim();
        if (needle.isEmpty()) {
            return List.of();
        }
        if (needle.length() > SEARCH_MAX) {
            throw new ValidationException("query is too long");
        }
        List<UUID> projectIds = authorizationService.listRunConsoleProjectIds(user);
        return projectIds.isEmpty() ? List.of() : messages.findOwnerChatsByContent(user.getId(), projectIds, needle);
    }

    public RepoChatEntity get(User user, UUID chatId) {
        return requireOwned(user, chatId);
    }

    public List<RepoChatMessageEntity> messages(User user, UUID chatId) {
        requireOwned(user, chatId);
        return messages.findByChatId(chatId);
    }

    public void delete(User user, UUID chatId) {
        requireOwned(user, chatId);
        // сначала отметка удаления: оборванный эвикцией ход проверяет её и не сохраняет ответ
        chats.markDeleted(chatId, Instant.now());
        agentPort.evict(chatId);
        deleteQuietly(paths.chatRoot(chatId));
    }

    public List<RepoChatChange> changes(User user, UUID chatId) {
        RepoChatEntity chat = requireReady(user, chatId);
        return git.listChanges(repoRoot(chat), paths.serviceDir(chatId), chat.getBaseHeadSha(), excludedPaths());
    }

    public String fileDiff(User user, UUID chatId, String path) {
        RepoChatEntity chat = requireReady(user, chatId);
        return git.fileDiff(repoRoot(chat), paths.serviceDir(chatId), chat.getBaseHeadSha(), path, excludedPaths());
    }

    public Patch patch(User user, UUID chatId) {
        RepoChatEntity chat = requireReady(user, chatId);
        Path patch = git.buildPatch(repoRoot(chat), paths.serviceDir(chatId), chat.getBaseHeadSha(), excludedPaths());
        String fileName = chat.getRepositoryAlias() + "-chat-" + chatId.toString().substring(0, 8) + ".patch";
        return new Patch(fileName, patch);
    }

    /** Чат владельца, доступный ему по правам на проект; иначе «не найдено». */
    public RepoChatEntity requireOwned(User user, UUID chatId) {
        RepoChatEntity chat = chats.findActiveById(chatId)
                .filter(found -> found.getOwnerUserId().equals(user.getId()))
                .orElseThrow(() -> new NotFoundException("Chat not found: " + chatId));
        authorizationService.requireLaunchFromRunConsole(chat.getProjectId(), user);
        return chat;
    }

    public RepoChatEntity requireReady(User user, UUID chatId) {
        RepoChatEntity chat = requireOwned(user, chatId);
        if (chat.getStatus() != RepoChatStatus.READY) {
            throw new ValidationException("Chat working copy is not ready: " + chat.getStatus());
        }
        return chat;
    }

    public Path repoRoot(RepoChatEntity chat) {
        return paths.repositoryRoot(chat.getId(), chat.getRepositoryAlias());
    }

    public Path sandboxRoot(RepoChatEntity chat) {
        return paths.chatRoot(chat.getId());
    }

    /** Служебные пути песочницы, которые не считаются изменениями пользователя. */
    public List<String> excludedPaths() {
        List<String> paths = new java.util.ArrayList<>();
        paths.add(RepoChatGitService.HGSDLC_DIR);
        paths.addAll(agentPort.agentSettingsRelativePaths());
        return List.copyOf(paths);
    }

    /** Закрывает чаты без активности дольше {@code retentionDays}: процесс и песочница освобождаются. */
    public int closeIdle(int retentionDays) {
        Instant cutoff = Instant.now().minusSeconds(Math.max(1, retentionDays) * 86_400L);
        List<RepoChatEntity> idle = chats.findActiveIdleBefore(
                List.of(RepoChatStatus.READY, RepoChatStatus.FAILED, RepoChatStatus.PREPARING), cutoff);
        int closed = 0;
        for (RepoChatEntity chat : idle) {
            // повторная проверка простоя в самом UPDATE: чат, в котором только что начался ход, не закрывается
            if (chats.closeIfIdle(chat.getId(), cutoff, Instant.now()) == 0) {
                continue;
            }
            agentPort.evict(chat.getId());
            deleteQuietly(paths.chatRoot(chat.getId()));
            closed++;
        }
        return closed;
    }

    /**
     * Отмечает активность чата и задаёт заголовок, если его ещё нет. Обновление точечное: удалённый
     * во время хода чат не должен «воскреснуть» из устаревшей сущности.
     */
    public void touch(UUID chatId, String titleIfMissing) {
        chats.touch(chatId, normalizeTitle(titleIfMissing), Instant.now());
    }

    /** Чат существует и не удалён. */
    public boolean isActive(UUID chatId) {
        return chats.findActiveById(chatId).isPresent();
    }

    /**
     * Имя ветки по правилам {@code git check-ref-format --branch}: допускает всё, что git принимает
     * (в том числе {@code #}, {@code +} и не-ASCII), и отсекает то, что git отвергнет или прочтёт как
     * опцию. Длина ограничена колонкой {@code base_branch}.
     */
    static boolean isValidBranchName(String branch) {
        if (branch == null || branch.isEmpty() || branch.length() > BRANCH_MAX) {
            return false;
        }
        if (branch.startsWith("-") || branch.startsWith("/") || branch.endsWith("/") || branch.endsWith(".")
                || branch.equals("@") || branch.contains("..") || branch.contains("//") || branch.contains("@{")) {
            return false;
        }
        for (int i = 0; i < branch.length(); i++) {
            char c = branch.charAt(i);
            if (c < 0x20 || c == 0x7f || c == ' ' || "~^:?*[\\".indexOf(c) >= 0) {
                return false;
            }
        }
        for (String component : branch.split("/")) {
            if (component.startsWith(".") || component.endsWith(".lock")) {
                return false;
            }
        }
        return true;
    }

    static String normalizeTitle(String title) {
        String value = TextUtil.trimToNull(title);
        if (value == null) {
            return null;
        }
        String firstLine = value.lines().map(String::trim).filter(line -> !line.isEmpty()).findFirst().orElse(value);
        return TextUtil.truncate(firstLine, TITLE_MAX);
    }

    private ProjectRepositoryEntity resolveRepository(UUID projectId, String alias) {
        String requested = TextUtil.trimToNull(alias);
        if (requested != null) {
            return projectRepositories.findByProjectIdAndAlias(projectId, requested)
                    .orElseThrow(() -> new ValidationException("Repository not found in project: " + requested));
        }
        List<ProjectRepositoryEntity> all = projectRepositories.findByProjectIdOrderByAliasAsc(projectId);
        if (all.isEmpty()) {
            throw new ValidationException("Project has no repositories");
        }
        if (all.size() > 1) {
            throw new ValidationException("Project has several repositories: repository_alias is required");
        }
        return all.get(0);
    }

    private ScmProviderConfig resolveProvider(Project project) {
        if (project.getScmProviderId() == null) {
            throw new ValidationException("Project has no SCM provider configured");
        }
        return scmProviderConfigService.getRequired(project.getScmProviderId());
    }

    void retryReleasedSandboxes() {
        Path root = paths.configuredChatsRoot().orElse(null);
        if (root == null || !Files.isDirectory(root)) {
            return;
        }
        try (var entries = Files.newDirectoryStream(root)) {
            for (Path entry : entries) {
                UUID id;
                try {
                    id = UUID.fromString(entry.getFileName().toString());
                } catch (IllegalArgumentException ignored) {
                    continue;
                }
                if (id.toString().equals(entry.getFileName().toString()) && chats.hasReleasedSandbox(id)) {
                    deleteQuietly(entry);
                }
            }
        } catch (IOException ex) {
            log.warn("repo chat sandbox scan failed for {}", root, ex);
        }
    }

    private static void deleteQuietly(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ex) {
                    log.warn("repo chat sandbox cleanup failed for {}: {}", path, ex.getMessage());
                }
            });
        } catch (IOException | UncheckedIOException ex) {
            log.warn("repo chat sandbox cleanup failed for {}: {}", root, ex.getMessage());
        }
    }

    public record Patch(String fileName, Path content) {
    }
}
