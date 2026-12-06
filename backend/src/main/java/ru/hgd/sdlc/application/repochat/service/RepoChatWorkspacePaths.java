package ru.hgd.sdlc.application.repochat.service;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Раскладка песочницы чата: {@code <workspace_root>/repo-chats/<chatId>} целиком принадлежит чату
 * (рабочая копия {@code <alias>}, служебные логи git и домашние каталоги агента).
 */
@Component
public class RepoChatWorkspacePaths {
    static final String REPO_CHATS_DIR = "repo-chats";
    private static final String SERVICE_DIR = ".repo-chat";
    private static final Pattern SAFE_ALIAS = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    private final SettingsService settingsService;

    public RepoChatWorkspacePaths(SettingsService settingsService) {
        this.settingsService = settingsService;
    }

    public Path chatsRoot() {
        return configuredChatsRoot().orElseThrow(() -> new ValidationException("Workspace root is not configured"));
    }

    Optional<Path> configuredChatsRoot() {
        return Optional.ofNullable(TextUtil.trimToNull(settingsService.getWorkspaceRoot()))
                .map(root -> Path.of(root).toAbsolutePath().normalize().resolve(REPO_CHATS_DIR));
    }

    public Path chatRoot(UUID chatId) {
        return chatsRoot().resolve(chatId.toString());
    }

    public Path repositoryRoot(UUID chatId, String alias) {
        if (alias == null || !SAFE_ALIAS.matcher(alias).matches() || ".".equals(alias) || "..".equals(alias)) {
            throw new ValidationException("Invalid repository alias: " + alias);
        }
        return chatRoot(chatId).resolve(alias);
    }

    /** Служебный каталог чата вне рабочей копии: логи git-команд и временные индексы. */
    public Path serviceDir(UUID chatId) {
        return chatRoot(chatId).resolve(SERVICE_DIR);
    }
}
