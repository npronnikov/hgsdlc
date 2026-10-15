package ru.hgd.sdlc.domain.project;

import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Locale;
import java.util.Set;

public final class RepositoryAlias {
    public static final String PRIMARY = "main";
    private static final Set<String> RESERVED = Set.of(
            ".",
            "..",
            ".git",
            ".hgsdlc",
            ".codex",
            ".opencode",
            ".claude",
            ".qwen",
            ".gigacode"
    );

    private RepositoryAlias() {
    }

    public static Set<String> reservedNames() {
        return RESERVED;
    }

    public static String requireValid(String rawAlias) {
        String alias = TextUtil.trimToNull(rawAlias);
        if (alias == null) {
            throw new ValidationException("repository alias is required");
        }
        if (!alias.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
            throw new ValidationException("repository alias must be a safe folder name: " + alias);
        }
        if (RESERVED.contains(alias.toLowerCase(Locale.ROOT))) {
            throw new ValidationException("repository alias is reserved: " + alias);
        }
        return alias;
    }

    public static String deriveFromUrl(String repoUrl) {
        String value = TextUtil.trimToNull(repoUrl);
        if (value == null) {
            return PRIMARY;
        }
        String normalized = value.replace('\\', '/');
        int slash = Math.max(normalized.lastIndexOf('/'), normalized.lastIndexOf(':'));
        String tail = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        if (tail.endsWith(".git")) {
            tail = tail.substring(0, tail.length() - 4);
        }
        String cleaned = tail.replaceAll("[^A-Za-z0-9._-]", "-");
        String trimmed = TextUtil.trimToNull(cleaned);
        return trimmed == null ? PRIMARY : requireValid(trimmed);
    }
}
