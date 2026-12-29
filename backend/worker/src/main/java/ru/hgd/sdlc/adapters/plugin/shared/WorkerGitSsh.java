package ru.hgd.sdlc.adapters.plugin.shared;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

public final class WorkerGitSsh {
    public static final String ENV = "HGSDLC_WORKER_GIT_SSH_DIR";
    private final Path directory;

    private WorkerGitSsh(Path directory) {
        this.directory = directory;
    }

    public Path directory() {
        return directory;
    }

    public String command() {
        // ssh parses -o as a configuration line after Git's shell has removed its quotes.
        return "/usr/bin/ssh -F /dev/null -i " + quote(directory.resolve("id_ed25519").toString())
                + " -o BatchMode=yes -o IdentitiesOnly=yes -o StrictHostKeyChecking=yes -o "
                + quote("UserKnownHostsFile=\"" + directory.resolve("known_hosts") + "\"");
    }

    private static String quote(String argument) {
        return "'" + argument.replace("'", "'\\''") + "'";
    }

    public static WorkerGitSsh load(String value, boolean landlock, Path workspace) {
        if (value == null || value.isEmpty()) return null;
        if (!landlock) throw new IllegalStateException(ENV + " requires a split worker with Landlock");
        try {
            var directory = Path.of(value);
            if (!directory.isAbsolute() || !directory.normalize().toString().equals(value)
                    || !directory.toRealPath().equals(directory)) {
                throw new IllegalStateException(ENV + " requires an absolute normalized path without symlinks");
            }
            if (directory.getParent() == null || directory.equals(Path.of(System.getProperty("user.home")))
                    || directory.startsWith(workspace) || workspace.startsWith(directory)) {
                throw new IllegalStateException(ENV + " requires a dedicated directory outside the workspace");
            }
            if (value.chars().anyMatch(c -> Character.isISOControl(c) || "\"\\%$".indexOf(c) >= 0)) {
                throw new IllegalStateException(ENV + " contains unsupported OpenSSH path characters");
            }
            var key = directory.resolve("id_ed25519");
            for (var file : List.of(key, directory.resolve("known_hosts"))) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !Files.isReadable(file)) {
                    throw new IllegalStateException(ENV + " requires a readable regular file " + file.getFileName());
                }
            }
            var permissions = PosixFilePermissions.toString(Files.getPosixFilePermissions(key));
            if (!Files.getOwner(key).getName().equals(System.getProperty("user.name"))
                    || !(permissions.equals("r--------") || permissions.equals("rw-------"))) {
                throw new IllegalStateException(ENV + " requires worker-owned id_ed25519 with mode 0400 or 0600");
            }
            return new WorkerGitSsh(directory);
        } catch (IOException | java.nio.file.InvalidPathException failure) {
            throw new IllegalStateException(ENV + " cannot validate directory", failure);
        }
    }
}
