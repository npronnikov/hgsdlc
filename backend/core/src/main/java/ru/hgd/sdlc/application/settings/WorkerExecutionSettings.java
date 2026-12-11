package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;

public record WorkerExecutionSettings(Function<String, Optional<SystemSetting>> settings) {
    public static final String WORKSPACE_ROOT_KEY = "runtime.workspace_root";
    public static final String CATALOG_REPO_URL_KEY = "catalog.repo_url";
    public static final String PROMPT_LANGUAGE_KEY = "runtime.prompt_language";
    public static final String AI_TIMEOUT_SECONDS_KEY = "runtime.ai_timeout_seconds";
    public static final String PROFILES_KEY = "_internal.execution_profiles";
    public static final String REVISION_KEY = "_internal.settings_revision";

    public static final String DEFAULT_CODING_MODEL_KEY = "runtime.default_coding_model";

    public String defaultCodingModel() {
        return settings.apply(DEFAULT_CODING_MODEL_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .map(TextUtil::trimToNull)
                .orElse(null);
    }

    public String workspaceRoot() {
        return text(WORKSPACE_ROOT_KEY, "/tmp/workspace");
    }

    public String catalogRepoUrl() {
        return text(CATALOG_REPO_URL_KEY, "");
    }

    private String text(String key, String fallback) {
        return settings.apply(key).map(SystemSetting::getSettingValue).filter(value -> !value.isBlank()).orElse(fallback);
    }

    public String promptLanguage(SettingsNormalizer normalizer) {
        return normalizer.normalizePromptLanguage(settings.apply(PROMPT_LANGUAGE_KEY)
                .map(SystemSetting::getSettingValue).orElse(null));
    }

    public int aiTimeoutSeconds() {
        return settings.apply(AI_TIMEOUT_SECONDS_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .map(Integer::parseInt)
                .orElse(900);
    }

    public OptionalLong revision() {
        return settings.apply(REVISION_KEY).map(WorkerExecutionSettings::parse).orElseGet(OptionalLong::empty);
    }

    public static long requireValidRevision(SystemSetting setting) {
        return parse(setting).orElseThrow(() -> new IllegalStateException("Execution settings revision is invalid"));
    }

    private static OptionalLong parse(SystemSetting setting) {
        try {
            long revision = Long.parseLong(setting.getSettingValue());
            return revision >= 0 ? OptionalLong.of(revision) : OptionalLong.empty();
        } catch (NumberFormatException invalid) {
            return OptionalLong.empty();
        }
    }
}
