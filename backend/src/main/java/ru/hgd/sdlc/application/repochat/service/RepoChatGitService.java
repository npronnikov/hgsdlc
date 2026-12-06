package ru.hgd.sdlc.application.repochat.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Git-операции песочницы чата. Только чтение: clone, изменения, diff и патч. Публикации
 * (commit/push/PR) здесь нет by design.
 *
 * <p>Изменения считаются через отдельный snapshot-индекс ({@code GIT_INDEX_FILE}) в служебном
 * каталоге чата: при каждом запросе в него читается базовый коммит, затем туда
 * добавляется содержимое рабочей копии, и diff берётся между базой и этим индексом. Так одним
 * запросом видны правки, новые файлы и локальные коммиты агента, а индекс самой рабочей копии не
 * меняется. Запросы к индексу одного чата сериализуются локом.
 */
@Slf4j
@Component
public class RepoChatGitService {
    static final String HGSDLC_DIR = ".hgsdlc";
    private static final int MAX_ERROR_CHARS = 2000;
    private static final long MAX_PREVIEW_BYTES = 2L * 1024 * 1024;
    static final String SNAPSHOT_INDEX = "snapshot.index";
    private static final Map<String, String> GIT_ENV = Map.of(
            "GIT_TERMINAL_PROMPT", "0",
            "GIT_ASKPASS", "",
            "GCM_INTERACTIVE", "never");

    private final ProcessExecutionPort processExecutionPort;
    private final ScmGitAuthService scmGitAuthService;
    private final GitOperationProperties gitOperationProperties;
    /** Локи snapshot-индексов по служебным каталогам чатов (страйпы): фиксированный набор. */
    private final Object[] snapshotLocks = java.util.stream.Stream.generate(Object::new).limit(64).toArray();

    public RepoChatGitService(
            ProcessExecutionPort processExecutionPort,
            ScmGitAuthService scmGitAuthService,
            GitOperationProperties gitOperationProperties
    ) {
        this.processExecutionPort = processExecutionPort;
        this.scmGitAuthService = scmGitAuthService;
        this.gitOperationProperties = gitOperationProperties;
    }

    /**
     * Клонирует ветку {@code baseBranch} в {@code repoRoot}. Credentials провайдера передаются
     * только через {@code -c http.extraHeader} этой команды и в {@code .git/config} не попадают.
     *
     * @return sha базового коммита
     */
    public String cloneRepository(
            Path repoRoot,
            Path serviceDir,
            String repoUrl,
            String baseBranch,
            ScmProviderConfig provider,
            List<String> excludedPaths
    ) {
        String url = TextUtil.trimToNull(repoUrl);
        if (url == null) {
            throw new ValidationException("Repository URL is empty");
        }
        List<String> clone = List.of("git", "clone", "--branch", baseBranch, "--single-branch", "--no-tags",
                "--", url, repoRoot.toString());
        if (scmGitAuthService.isHttpRepoUrl(url)) {
            clone = scmGitAuthService.applyHttpAuth(clone, url, provider);
        }
        GitResult result = git(clone, repoRoot.getParent(), serviceDir, Map.of());
        if (result.exitCode() != 0) {
            throw new ValidationException("git clone failed: " + sanitizeError(result.stderr()));
        }
        writeInfoExclude(repoRoot, excludedPaths);
        GitResult head = git(List.of("git", "rev-parse", "HEAD"), repoRoot, serviceDir, Map.of());
        if (head.exitCode() != 0) {
            throw new ValidationException("Failed to resolve HEAD after clone");
        }
        return head.stdout().trim();
    }

    /** Ветки удалённого репозитория и его ветка по умолчанию ({@code HEAD}; может быть null). */
    public record RemoteBranches(String defaultBranch, List<String> branches) {
        static RemoteBranches empty() {
            return new RemoteBranches(null, List.of());
        }
    }

    /**
     * Ветки и ветка по умолчанию удалённого репозитория. Если определить их не удалось
     * (недоступен remote, пустой репозиторий, нет прав), результат пустой — вызывающий
     * откатывается на ручной ввод ветки.
     */
    public RemoteBranches listRemoteBranches(String repoUrl, ScmProviderConfig provider) {
        String url = TextUtil.trimToNull(repoUrl);
        if (url == null) {
            return RemoteBranches.empty();
        }
        Path scratch = null;
        try {
            scratch = Files.createTempDirectory("repo-chat-probe");
            Files.createDirectories(scratch.resolve("logs"));
            List<String> command = List.of("git", "ls-remote", "--symref", "--", url, "HEAD", "refs/heads/*");
            if (scmGitAuthService.isHttpRepoUrl(url)) {
                command = scmGitAuthService.applyHttpAuth(command, url, provider);
            }
            GitResult result = git(command, scratch, scratch, Map.of());
            if (result.exitCode() != 0) {
                return RemoteBranches.empty();
            }
            String defaultBranch = null;
            List<String> branches = new ArrayList<>();
            String symref = "ref: refs/heads/";
            for (String line : result.stdout().split("\\R")) {
                if (line.startsWith(symref) && line.endsWith("\tHEAD")) {
                    defaultBranch = TextUtil.trimToNull(line.substring(symref.length(), line.length() - "\tHEAD".length()));
                    continue;
                }
                int tab = line.indexOf('\t');
                if (tab > 0 && line.startsWith("refs/heads/", tab + 1)) {
                    branches.add(line.substring(tab + 1 + "refs/heads/".length()));
                }
            }
            branches.sort(String::compareToIgnoreCase);
            return new RemoteBranches(defaultBranch, List.copyOf(branches));
        } catch (IOException | RuntimeException ex) {
            return RemoteBranches.empty();
        } finally {
            if (scratch != null) {
                deleteRecursively(scratch);
            }
        }
    }

    /** Только ветка по умолчанию удалённого репозитория или {@code null}. */
    public String resolveDefaultBranch(String repoUrl, ScmProviderConfig provider) {
        return listRemoteBranches(repoUrl, provider).defaultBranch();
    }

    private static void deleteRecursively(Path root) {
        try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(RepoChatGitService::deleteQuietly);
        } catch (IOException ignored) {
            // временный каталог пробы: остаток уберёт ОС
        }
    }

    public List<RepoChatChange> listChanges(Path repoRoot, Path serviceDir, String baseSha, List<String> excludedPaths) {
        return withSnapshotIndex(repoRoot, serviceDir, baseSha, excludedPaths, env -> {
            GitResult nameStatus = git(List.of("git", "diff", "--cached", "--name-status", "-z", "--find-renames",
                    baseSha, "--"), repoRoot, serviceDir, env);
            GitResult numstat = git(List.of("git", "diff", "--cached", "--numstat", "-z", "--find-renames",
                    baseSha, "--"), repoRoot, serviceDir, env);
            if (nameStatus.exitCode() != 0 || numstat.exitCode() != 0) {
                throw new ValidationException("Failed to read working copy changes");
            }
            return parseChanges(nameStatus.stdout(), numstat.stdout());
        });
    }

    public String fileDiff(Path repoRoot, Path serviceDir, String baseSha, String path, List<String> excludedPaths) {
        String sanitized = sanitizePath(path);
        return withSnapshotIndex(repoRoot, serviceDir, baseSha, excludedPaths, env -> {
            // для переименованного файла в pathspec нужны оба пути, иначе git покажет его как новый
            GitResult nameStatus = git(List.of("git", "diff", "--cached", "--name-status", "-z", "--find-renames",
                    baseSha, "--"), repoRoot, serviceDir, env);
            if (nameStatus.exitCode() != 0) {
                throw new ValidationException("Failed to read diff for path: " + sanitized);
            }
            List<String> command = new ArrayList<>(List.of("git", "--literal-pathspecs", "diff", "--cached", "--no-color", "--find-renames",
                    baseSha, "--", sanitized));
            parseChanges(nameStatus.stdout(), "").stream()
                    .filter(change -> sanitized.equals(change.path()) && change.oldPath() != null)
                    .findFirst()
                    .ifPresent(change -> command.add(change.oldPath()));
            GitResult diff = git(command, repoRoot, serviceDir, env, MAX_PREVIEW_BYTES);
            if (diff.exitCode() != 0) {
                throw new ValidationException("Failed to read diff for path: " + sanitized);
            }
            return diff.stdout();
        });
    }

    /**
     * Патч всех изменений относительно базы, применимый {@code git apply} (включая бинарные файлы).
     * Вызывающий удаляет файл патча после передачи.
     */
    public Path buildPatch(Path repoRoot, Path serviceDir, String baseSha, List<String> excludedPaths) {
        return withSnapshotIndex(repoRoot, serviceDir, baseSha, excludedPaths, env -> {
            Path stdout = serviceDir.resolve("logs").resolve(UUID.randomUUID() + ".patch");
            Path stderr = stdout.resolveSibling(stdout.getFileName() + ".err");
            Map<String, String> environment = new HashMap<>(GIT_ENV);
            environment.putAll(env);
            boolean ready = false;
            try {
                var result = processExecutionPort.execute(new ProcessExecutionPort.ProcessExecutionRequest(
                        null, List.of("git", "diff", "--cached", "--binary", "--no-color", "--find-renames", baseSha, "--"),
                        repoRoot, environment, gitOperationProperties.getTimeoutSeconds(), stdout, stderr, false, 1));
                if (result.exitCode() != 0) throw new ValidationException("Failed to build patch");
                if (Files.size(stdout) == 0) throw new ValidationException("No changes to export");
                ready = true;
                return stdout;
            } catch (IOException ex) {
                throw new ValidationException("Failed to build patch");
            } finally {
                deleteQuietly(stderr);
                if (!ready) deleteQuietly(stdout);
            }
        });
    }

    private <T> T withSnapshotIndex(
            Path repoRoot,
            Path serviceDir,
            String baseSha,
            List<String> excludedPaths,
            SnapshotAction<T> action
    ) {
        if (TextUtil.trimToNull(baseSha) == null) {
            throw new ValidationException("Working copy is not ready");
        }
        Path index = serviceDir.resolve(SNAPSHOT_INDEX);
        Map<String, String> env = Map.of("GIT_INDEX_FILE", index.toString());
        synchronized (snapshotLocks[Math.floorMod(serviceDir.toAbsolutePath().normalize().hashCode(),
                snapshotLocks.length)]) {
            try {
                refreshSnapshot(repoRoot, serviceDir, baseSha, excludedPaths, index, env);
            } catch (ValidationException first) {
                // индекс мог повредиться (обрыв процесса, правка извне): пересобираем с нуля один раз
                log.debug("repo chat snapshot index rebuild: {}", first.getMessage());
                deleteSnapshotIndex(index);
                refreshSnapshot(repoRoot, serviceDir, baseSha, excludedPaths, index, env);
            }
            return action.run(env);
        }
    }

    /**
     * Приводит snapshot-индекс к текущей рабочей копии: сначала восстанавливает состав файлов базового
     * коммита, чтобы новые правила игнорирования действовали и после предыдущего снимка.
     */
    private void refreshSnapshot(Path repoRoot, Path serviceDir, String baseSha, List<String> excludedPaths,
                                 Path index, Map<String, String> env) {
        // lock-файл остаётся, если git был убит по таймауту; запросы чата сериализованы, так что он ничей
        deleteQuietly(index.resolveSibling(index.getFileName() + ".lock"));
        GitResult readTree = git(List.of("git", "read-tree", baseSha), repoRoot, serviceDir, env);
        if (readTree.exitCode() != 0) {
            deleteSnapshotIndex(index);
            throw new ValidationException("Failed to read base commit");
        }
        GitResult added = git(List.of("git", "add", "-A", "--", "."), repoRoot, serviceDir, env);
        if (added.exitCode() != 0) {
            throw new ValidationException("Failed to snapshot working copy: " + sanitizeError(added.stderr()));
        }
        if (!excludedPaths.isEmpty()) {
            // служебные файлы песочницы возвращаются к базовой версии (или пропадают, если их не было)
            List<String> reset = new ArrayList<>(List.of("git", "reset", "-q", baseSha, "--"));
            reset.addAll(excludedPaths);
            GitResult restored = git(reset, repoRoot, serviceDir, env);
            if (restored.exitCode() != 0) {
                throw new ValidationException("Failed to exclude sandbox files: " + sanitizeError(restored.stderr()));
            }
        }
    }

    private static void deleteSnapshotIndex(Path index) {
        deleteQuietly(index);
        deleteQuietly(index.resolveSibling(index.getFileName() + ".lock"));
    }

    private void writeInfoExclude(Path repoRoot, List<String> excludedPaths) {
        Path exclude = repoRoot.resolve(".git").resolve("info").resolve("exclude");
        StringBuilder lines = new StringBuilder("\n# hgsdlc repo chat\n");
        for (String path : excludedPaths) {
            lines.append('/').append(path).append('\n');
        }
        try {
            Files.createDirectories(exclude.getParent());
            Files.writeString(exclude, lines.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new ValidationException("Failed to prepare working copy excludes");
        }
    }

    static List<RepoChatChange> parseChanges(String nameStatusZ, String numstatZ) {
        Map<String, int[]> numstat = parseNumstat(numstatZ);
        Map<String, Boolean> binary = new HashMap<>();
        for (Map.Entry<String, int[]> entry : numstat.entrySet()) {
            binary.put(entry.getKey(), entry.getValue() == null);
        }
        List<RepoChatChange> changes = new ArrayList<>();
        String[] tokens = (nameStatusZ == null ? "" : nameStatusZ).split("\0");
        int i = 0;
        while (i < tokens.length) {
            String status = tokens[i];
            if (status.isEmpty()) {
                i++;
                continue;
            }
            char kind = status.charAt(0);
            String oldPath = null;
            String path;
            if ((kind == 'R' || kind == 'C') && i + 2 < tokens.length) {
                oldPath = tokens[i + 1];
                path = tokens[i + 2];
                i += 3;
            } else if (i + 1 < tokens.length) {
                path = tokens[i + 1];
                i += 2;
            } else {
                break;
            }
            int[] counts = numstat.get(path);
            changes.add(new RepoChatChange(path, oldPath, String.valueOf(kind),
                    counts == null ? null : counts[0], counts == null ? null : counts[1]));
        }
        return changes;
    }

    /** {@code added\tdeleted\tpath\0} или для переименований {@code added\tdeleted\t\0old\0new\0}; "-" = бинарный. */
    private static Map<String, int[]> parseNumstat(String numstatZ) {
        Map<String, int[]> result = new LinkedHashMap<>();
        String[] tokens = (numstatZ == null ? "" : numstatZ).split("\0");
        int i = 0;
        while (i < tokens.length) {
            String token = tokens[i];
            String[] parts = token.split("\t", 3);
            if (parts.length < 3) {
                i++;
                continue;
            }
            String path = parts[2];
            if (path.isEmpty() && i + 2 < tokens.length) {
                path = tokens[i + 2];
                i += 3;
            } else {
                i++;
            }
            boolean isBinary = "-".equals(parts[0]) || "-".equals(parts[1]);
            result.put(path, isBinary ? null : new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1])});
        }
        return result;
    }

    static String sanitizePath(String path) {
        if (path == null || path.isEmpty()) {
            throw new ValidationException("path is required");
        }
        String normalized = path.replace(java.io.File.separatorChar, '/');
        if (normalized.startsWith("/") || normalized.contains("\0")) {
            throw new ValidationException("Invalid path: " + path);
        }
        for (String segment : normalized.split("/")) {
            if ("..".equals(segment)) {
                throw new ValidationException("Invalid path: " + path);
            }
        }
        return normalized;
    }

    /** Убирает возможные credentials из URL в сообщении git и обрезает его. */
    static String sanitizeError(String stderr) {
        String value = TextUtil.trimToNull(stderr);
        if (value == null) {
            return "unknown git error";
        }
        String redacted = value.replaceAll("://[^/@\\s]+@", "://***@")
                .replaceAll("(?i)(authorization:\\s*basic\\s+)\\S+", "$1***");
        return TextUtil.truncate(redacted, MAX_ERROR_CHARS);
    }

    private GitResult git(List<String> command, Path workingDirectory, Path serviceDir, Map<String, String> extraEnv) {
        return git(command, workingDirectory, serviceDir, extraEnv, 0);
    }

    private GitResult git(List<String> command, Path workingDirectory, Path serviceDir,
                          Map<String, String> extraEnv, long maxBytes) {
        String id = UUID.randomUUID().toString();
        Path stdout = serviceDir.resolve("logs").resolve(id + ".out");
        Path stderr = serviceDir.resolve("logs").resolve(id + ".err");
        Map<String, String> env = new HashMap<>(GIT_ENV);
        env.putAll(extraEnv);
        try {
            ProcessExecutionPort.ProcessExecutionResult result = processExecutionPort.execute(
                    new ProcessExecutionPort.ProcessExecutionRequest(
                            null, command, workingDirectory, env, gitOperationProperties.getTimeoutSeconds(),
                            stdout, stderr, false, maxBytes > 0 ? 1 : 0));
            if (maxBytes > 0 && Files.exists(stdout) && Files.size(stdout) > maxBytes) {
                throw new ValidationException("Diff exceeds the preview limit; download the patch");
            }
            String output = maxBytes > 0 && Files.exists(stdout)
                    ? new String(Files.readAllBytes(stdout), StandardCharsets.UTF_8)
                    : nullToEmpty(result.stdout());
            return new GitResult(result.exitCode(), output, nullToEmpty(result.stderr()));
        } catch (IOException ex) {
            throw new ValidationException("git command failed: " + sanitizeError(ex.getMessage()));
        } finally {
            deleteQuietly(stdout);
            deleteQuietly(stderr);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // служебный лог: остаток удалится вместе с каталогом чата
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record GitResult(int exitCode, String stdout, String stderr) {}

    @FunctionalInterface
    private interface SnapshotAction<T> {
        T run(Map<String, String> env);
    }
}
