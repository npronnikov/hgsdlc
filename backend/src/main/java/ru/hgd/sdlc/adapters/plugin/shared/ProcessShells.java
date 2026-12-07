package ru.hgd.sdlc.adapters.plugin.shared;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class ProcessShells {
    private ProcessShells() {
    }

    public static List<String> bashCommand(String command) {
        return bashCommand(command, true);
    }

    public static List<String> bashCommand(String command, boolean login) {
        return List.of(bashExecutable(), login ? "-lc" : "-c", command);
    }

    public static String bashExecutable() {
        if (!isWindows()) {
            return "bash";
        }
        for (Path candidate : windowsBashCandidates(System.getenv())) {
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        return "bash";
    }

    public static String resolveShellExecutable(String shell) {
        if (shell != null && shell.trim().equalsIgnoreCase("bash")) {
            return bashExecutable();
        }
        return shell;
    }

    public static void configureBashEnvironment(ProcessBuilder builder) {
        if (!isWindows() || builder == null || builder.command().isEmpty() || !isBashExecutable(builder.command().getFirst())) {
            return;
        }
        List<Path> toolDirs = windowsBashToolDirectories(builder.command().getFirst());
        if (toolDirs.isEmpty()) {
            return;
        }
        Map<String, String> environment = builder.environment();
        String pathKey = pathKey(environment);
        String currentPath = environment.getOrDefault(pathKey, "");
        List<String> missingDirs = toolDirs.stream()
                .map(Path::toString)
                .filter(dir -> !pathContains(currentPath, dir))
                .toList();
        if (missingDirs.isEmpty()) {
            return;
        }
        String prefix = String.join(File.pathSeparator, missingDirs);
        environment.put(pathKey, currentPath.isBlank() ? prefix : prefix + File.pathSeparator + currentPath);
    }

    static List<Path> windowsBashCandidates(Map<String, String> environment) {
        Set<Path> candidates = new LinkedHashSet<>();
        addEnvironmentGitRoot(candidates, environment, "ProgramFiles", "Git");
        addEnvironmentGitRoot(candidates, environment, "ProgramFiles(x86)", "Git");
        addEnvironmentGitRoot(candidates, environment, "LOCALAPPDATA", "Programs", "Git");
        addPathGitRoots(candidates, environment);
        addGitRootCandidates(candidates, Path.of("C:\\Program Files\\Git"));
        addGitRootCandidates(candidates, Path.of("C:\\Program Files (x86)\\Git"));
        return new ArrayList<>(candidates);
    }

    private static void addEnvironmentGitRoot(
            Set<Path> candidates,
            Map<String, String> environment,
            String variable,
            String... relativeSegments
    ) {
        String value = environmentValue(environment, variable);
        if (value == null || value.isBlank()) {
            return;
        }
        Path root = Path.of(value);
        for (String segment : relativeSegments) {
            root = root.resolve(segment);
        }
        addGitRootCandidates(candidates, root);
    }

    private static void addPathGitRoots(Set<Path> candidates, Map<String, String> environment) {
        String path = environmentValue(environment, "PATH");
        if (path == null || path.isBlank()) {
            return;
        }
        for (String rawEntry : path.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            String entry = rawEntry.trim();
            if (entry.length() >= 2 && entry.startsWith("\"") && entry.endsWith("\"")) {
                entry = entry.substring(1, entry.length() - 1);
            }
            if (entry.isBlank()) {
                continue;
            }
            Path directory = Path.of(entry);
            String name = fileName(directory);
            if ("cmd".equalsIgnoreCase(name) || "bin".equalsIgnoreCase(name)) {
                Path root = directory.getParent();
                if (root != null && "usr".equalsIgnoreCase(fileName(root))) {
                    root = root.getParent();
                }
                addGitRootCandidates(candidates, root);
            }
            candidates.add(directory.resolve("bash.exe"));
        }
    }

    private static void addGitRootCandidates(Set<Path> candidates, Path root) {
        if (root == null) {
            return;
        }
        candidates.add(root.resolve("usr").resolve("bin").resolve("bash.exe"));
        candidates.add(root.resolve("bin").resolve("bash.exe"));
    }

    private static String environmentValue(Map<String, String> environment, String name) {
        if (environment == null) {
            return null;
        }
        return environment.entrySet().stream()
                .filter(entry -> name.equalsIgnoreCase(entry.getKey()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
    }

    private static List<Path> windowsBashToolDirectories(String executable) {
        Set<Path> directories = new LinkedHashSet<>();
        addToolDirectories(directories, Path.of(executable));
        for (Path candidate : windowsBashCandidates(System.getenv())) {
            if (Files.isRegularFile(candidate)) {
                addToolDirectories(directories, candidate);
            }
        }
        return new ArrayList<>(directories);
    }

    private static void addToolDirectories(Set<Path> directories, Path bashPath) {
        if (bashPath == null || bashPath.getParent() == null) {
            return;
        }
        Path parent = bashPath.getParent();
        Path grandparent = parent.getParent();
        if (grandparent != null && "usr".equalsIgnoreCase(fileName(grandparent))) {
            directories.add(parent);
            Path root = grandparent.getParent();
            if (root != null) {
                directories.add(root.resolve("bin"));
            }
            return;
        }
        if ("bin".equalsIgnoreCase(fileName(parent)) && grandparent != null) {
            directories.add(grandparent.resolve("usr").resolve("bin"));
            directories.add(parent);
        }
    }

    private static boolean isBashExecutable(String executable) {
        if (executable == null || executable.isBlank()) {
            return false;
        }
        String normalized = executable.trim().replace('\\', '/').toLowerCase(Locale.ROOT);
        return "bash".equals(normalized) || normalized.endsWith("/bash") || normalized.endsWith("/bash.exe");
    }

    private static String pathKey(Map<String, String> environment) {
        if (environment.containsKey("Path")) {
            return "Path";
        }
        if (environment.containsKey("PATH")) {
            return "PATH";
        }
        return environment.keySet().stream()
                .filter(key -> "path".equalsIgnoreCase(key))
                .findFirst()
                .orElse("PATH");
    }

    private static boolean pathContains(String path, String candidate) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String normalizedCandidate = normalizePathEntry(candidate);
        return List.of(path.split(java.util.regex.Pattern.quote(File.pathSeparator))).stream()
                .map(ProcessShells::normalizePathEntry)
                .anyMatch(normalizedCandidate::equals);
    }

    private static String normalizePathEntry(String value) {
        return value == null ? "" : value.replace('\\', '/').toLowerCase(Locale.ROOT);
    }

    private static String fileName(Path path) {
        return path.getFileName() == null ? "" : path.getFileName().toString();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
