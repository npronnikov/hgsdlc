package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.model.ExecutionModelProfile;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

public class ExecutionModelProfiles {
    public static final String SETTING_KEY = "_internal.execution_profiles";

    private final SettingsRepository settings;
    private final ObjectMapper mapper;
    private final String executionProfile;
    private final String credentialScope;

    public ExecutionModelProfiles(SettingsRepository settings, ObjectMapper mapper, String executionProfile,
            String credentialScope) {
        this.settings = settings;
        this.mapper = mapper;
        this.executionProfile = executionProfile;
        this.credentialScope = credentialScope;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public List<Selection> current() {
        long revision = new WorkerExecutionSettings(settings::findById).revision()
                .orElseThrow(RunModelException::catalogUnavailable);
        var stored = settings.findById(SETTING_KEY).orElseThrow(RunModelException::catalogUnavailable);
        try {
            return decode(mapper.readTree(stored.getSettingValue()), revision);
        } catch (IOException | IllegalArgumentException | IllegalStateException invalid) {
            throw RunModelException.catalogUnavailable();
        }
    }

    void validateBootstrapManifest(JsonNode manifest) {
        if (decode(manifest, 0).isEmpty()) {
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
