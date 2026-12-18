package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

public class BenchmarkSourceAccess {
    private static final Set<RunLaunchSource> SOURCE_TYPES = Set.of(
            RunLaunchSource.PRODUCT_UI, RunLaunchSource.RUN_CONSOLE,
            RunLaunchSource.SCHEDULE, RunLaunchSource.EXTERNAL_API);

    private final AuthorizationService authorization;
    private final UserIdentityQueries users;

    public BenchmarkSourceAccess(AuthorizationService authorization, UserIdentityQueries users) {
        this.authorization = authorization;
        this.users = users;
    }

    static boolean isProductionSource(RunEntity run) {
        return !run.isDebugMode() && SOURCE_TYPES.contains(run.getLaunchSource());
    }

    static List<String> normalizeAliases(List<String> aliases) {
        if (aliases == null || aliases.isEmpty()) throw new ValidationException("repository_aliases are required");
        TreeSet<String> result = new TreeSet<>();
        for (String alias : aliases) {
            if (alias == null || !alias.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) {
                throw new ValidationException("Invalid repository alias: " + alias);
            }
            if (!result.add(alias)) throw new ValidationException("Duplicate repository alias: " + alias);
        }
        return List.copyOf(result);
    }

    static String manifestChangeReason(ObjectMapper json, String savedManifestJson, BenchmarkSourceHealth health) {
        if (!"HEALTHY".equals(health.status())) {
            return health.reason() == null ? "Source Run is unavailable" : health.reason();
        }
        try {
            if (json.readTree(savedManifestJson).equals(json.valueToTree(health.manifest()))) return null;
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            return "Stored Source Run manifest is invalid";
        }
        return "Source Run workspace contents changed since the manifest was saved";
    }

    static String flowRepositoryAlias(ObjectMapper json, RunEntity source, List<String> aliases) throws IOException {
        String saved = null;
        if (source.getLaunchParamsJson() != null && !source.getLaunchParamsJson().isBlank()) {
            JsonNode launch = json.readTree(source.getLaunchParamsJson());
            saved = launch.path("flowRepositoryAlias").asText(null);
            if (saved == null || saved.isBlank()) saved = launch.path("flow_repository_alias").asText(null);
        }
        return saved != null && aliases.contains(saved) ? saved : aliases.getFirst();
    }

    void requireCurrentProjectAccess(UUID projectId, UUID actorId) {
        var actor = users.findById(actorId)
                .filter(User::isEnabled)
                .filter(user -> user.hasAnyRole(Role.ADMIN, Role.FLOW_CONFIGURATOR))
                .orElseThrow(() -> new ForbiddenException("Benchmark access is required"));
        authorization.requireProjectView(projectId, actor);
    }
}
