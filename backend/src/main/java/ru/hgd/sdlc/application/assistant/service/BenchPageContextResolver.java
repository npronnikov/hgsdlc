package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunService;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Read-only assistant context for the Run-based benchmark pages. */
@Component
@RequiredArgsConstructor
public class BenchPageContextResolver implements PageContextResolver {
    private final BenchmarkRunService runs;
    private final AuthorizationService authorization;
    private final ObjectMapper json;

    @Override
    public boolean supports(AssistantScreen screen) {
        return screen == AssistantScreen.BENCHMARK;
    }

    @Override
    public List<AssistantPageContextService.ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user) {
        if (!user.hasAnyRole(Role.ADMIN, Role.FLOW_CONFIGURATOR)) return List.of();
        List<UUID> accessible = authorization.listAccessibleProjects(user).stream().map(p -> p.getId()).toList();
        String route = context == null || context.ui() == null ? null : context.ui().route();
        UUID runId = runIdFromRoute(route);
        if (runId != null) {
            var run = runs.get(runId);
            if (!accessible.contains(run.projectId())) return List.of();
            return List.of(new AssistantPageContextService.ContextBlock("BENCHMARK_RUN", runId.toString(),
                    AssistantContextRender.json(json, Map.of("run", run))));
        }
        var recent = accessible.stream().flatMap(projectId -> runs.list(projectId).stream())
                .sorted((a, b) -> b.createdAt().compareTo(a.createdAt())).limit(20).toList();
        return List.of(new AssistantPageContextService.ContextBlock("BENCHMARK_RUNS", "registry",
                AssistantContextRender.json(json, Map.of("runs", recent))));
    }

    private static UUID runIdFromRoute(String route) {
        if (route == null) return null;
        String[] parts = route.split("/");
        if (parts.length == 3 && "benchmark".equals(parts[1])) return AssistantContextRender.parseUuid(parts[2]);
        return null;
    }
}
