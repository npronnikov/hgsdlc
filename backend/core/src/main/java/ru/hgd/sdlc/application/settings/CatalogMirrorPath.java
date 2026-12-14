package ru.hgd.sdlc.application.settings;

import java.nio.file.Path;
import java.util.Locale;

final class CatalogMirrorPath {
    private CatalogMirrorPath() {}

    static String repoKey(String repoUrl) {
        return Integer.toHexString(repoUrl.toLowerCase(Locale.ROOT).hashCode());
    }

    static Path resolvePath(String workspaceRoot, String repoUrl) {
        return root(workspaceRoot).resolve(repoKey(repoUrl));
    }

    static Path root(String workspaceRoot) {
        return Path.of(workspaceRoot).toAbsolutePath().normalize().resolve(".catalog-repo");
    }
}
