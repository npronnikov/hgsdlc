package ru.hgd.sdlc.adapters.persistence.assistant;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.port.out.AssistantPageAccess;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

/** Authorize from persisted page identity, even when the client omits the page data on a later turn. */
@RequiredArgsConstructor
public class AssistantPageAccessBridge implements AssistantPageAccess {
    private final UserIdentityQueries users;
    private final AuthorizationService authorization;
    private final ProjectAccess projects;
    private final JdbcTemplate jdbc;

    @Override
    public void requireView(UUID userId, String key) {
        User user = users.findById(userId).filter(User::isEnabled)
                .orElseThrow(() -> new ForbiddenException("The assistant user is no longer available"));
        if (key == null) throw invalid();
        String[] parts = key.split(":", -1);
        if (parts.length < 2 || parts[1].isBlank()) throw invalid();
        String kind = parts[0];
        boolean composite = kind.equals("draft") || kind.equals("benchmark-case");
        if (parts.length != (composite ? 3 : 2)) throw invalid();
        String value = parts[1];
        switch (kind) {
            case "run" -> authorization.requireRunView(id(value), user);
            case "gate" -> authorization.requireGateRespond(id(value), user);
            case "project-settings" -> projects.requireProjectView(id(value), user);
            case "project-autonomy" -> {
                id(value);
                requireAnalytics(user);
            }
            case "flow-editor", "skill-editor", "subagent-editor", "flow-debug" -> authorization.requireCatalogView(user);
            case "benchmark", "benchmark-run", "benchmark-case" -> {
                requireBenchmark(user);
                UUID project = switch (kind) {
                    case "benchmark" -> project("SELECT project_id FROM benchmarks WHERE id=?", id(value));
                    case "benchmark-run" -> project("SELECT project_id FROM benchmark_runs WHERE id=?", id(value));
                    default -> project("""
                            SELECT r.project_id FROM benchmark_runs r
                            JOIN benchmark_run_cases c ON c.benchmark_run_id = r.id
                            WHERE r.id=? AND c.id=?
                            """, id(value), id(parts[2]));
                };
                projects.requireProjectView(project, user);
            }
            case "draft" -> {
                id(parts[2]);
                switch (value) {
                    case "FLOW_EDITOR", "SKILL_EDITOR", "SUBAGENT_EDITOR" -> authorization.requireCatalogEdit(user);
                    case "BENCHMARK" -> requireBenchmark(user);
                    default -> throw invalid();
                }
            }
            case "screen" -> {
                var screen = AssistantScreen.fromString(value);
                if (!screen.name().equals(value) || screen == AssistantScreen.UNKNOWN) throw invalid();
                switch (screen) {
                    case USERS -> authorization.requireUsersManage(user);
                    case SETTINGS -> authorization.requireSettingsView(user);
                    case FLOWS, SKILLS, SUBAGENTS, FLOW_EDITOR, SKILL_EDITOR, SUBAGENT_EDITOR, FLOW_DEBUG ->
                            authorization.requireCatalogView(user);
                    case ANALYTICS, AUTONOMY -> requireAnalytics(user);
                    case BENCHMARK -> requireBenchmark(user);
                    default -> authorization.requireAuthenticated(user, "Login required");
                }
            }
            default -> throw invalid();
        }
    }

    private void requireBenchmark(User user) {
        if (!authorization.isPlatformOperator(user)) throw new ForbiddenException("Benchmark unavailable");
    }

    private void requireAnalytics(User user) {
        if (!authorization.canViewAnalytics(user)) throw new ForbiddenException("Analytics unavailable");
    }

    private UUID project(String sql, UUID... ids) {
        return jdbc.queryForList(sql, UUID.class, (Object[]) ids).stream().findFirst()
                .orElseThrow(() -> new NotFoundException("Benchmark object not found"));
    }

    private static UUID id(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (!id.toString().equals(value)) throw invalid();
            return id;
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
    }

    private static ValidationException invalid() {
        return new ValidationException("Invalid assistant page key");
    }
}
