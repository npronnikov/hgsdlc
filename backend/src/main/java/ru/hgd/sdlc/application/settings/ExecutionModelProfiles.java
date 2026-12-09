package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.model.ExecutionModelProfile;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

public class ExecutionModelProfiles {
    private final SystemSettingStore settings;
    private final ObjectMapper mapper;
    private final String executionProfile;
    private final String credentialScope;

    public ExecutionModelProfiles(SystemSettingStore settings, ObjectMapper mapper, String executionProfile,
            String credentialScope) {
        this.settings = settings;
        this.mapper = mapper;
        this.executionProfile = executionProfile;
        this.credentialScope = credentialScope;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public List<Selection> current() {
        var revision = settings.findSetting(SystemSettingStore.SETTINGS_REVISION_KEY);
        var stored = settings.findSetting(SystemSettingStore.EXECUTION_PROFILES_KEY);
        if (revision.isEmpty() || stored.isEmpty()) {
            throw RunModelException.catalogUnavailable();
        }
        try {
            long settingsRevision = ExecutionSettingsRevisions.parse(revision.orElseThrow());
            return decode(mapper.readTree(stored.orElseThrow().getSettingValue()), settingsRevision);
        } catch (IOException | IllegalArgumentException | IllegalStateException invalid) {
            throw RunModelException.catalogUnavailable();
        }
    }

    private List<Selection> decode(JsonNode root, long settingsRevision) {
        if (root == null || !root.path("schema_version").isIntegralNumber()
                || !root.path("schema_version").canConvertToInt() || root.path("schema_version").intValue() != 1) {
            throw RunModelException.catalogUnavailable();
        }
        var profile = root.path("profiles").path(executionProfile);
        var revision = profile.path("profile_revision").textValue();
        var scopes = profile.path("credential_scopes");
        if (!scopes.isArray()) {
            throw RunModelException.catalogUnavailable();
        }
        var result = new ArrayList<Selection>();
        var seen = new HashSet<String>();
        for (var scope : scopes) {
            if (!credentialScope.equals(scope.path("credential_scope").textValue())) {
                continue;
            }
            String agent = scope.path("coding_agent").textValue();
            if (!seen.add(agent)) {
                throw RunModelException.catalogUnavailable();
            }
            result.add(new Selection(new ExecutionModelProfile(agent, executionProfile, revision, credentialScope,
                    scope.path("credential_scope_revision").textValue()), settingsRevision));
        }
        return List.copyOf(result);
    }
}
