package ru.hgd.sdlc.application.execution.command;

import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.regex.Pattern;

public record RunModelCatalogConfirmation(int schemaVersion, String profileKey, long catalogRevision) {
    public static final int SCHEMA_VERSION = 1;
    private static final Pattern PROFILE_KEY = Pattern.compile("v1:[a-f0-9]{64}");

    public RunModelCatalogConfirmation {
        if (schemaVersion != SCHEMA_VERSION) {
            throw new ValidationException("Unsupported model_catalog_confirmation schema_version");
        }
        if (!validProfileKey(profileKey) || catalogRevision < 1) {
            throw new ValidationException("Invalid model_catalog_confirmation profile_key or catalog_revision");
        }
    }

    private static boolean validProfileKey(String key) {
        return key != null && (PROFILE_KEY.matcher(key).matches()
                || key.startsWith("agent:") && CodingAgents.isSupported(key.substring("agent:".length())));
    }
}
