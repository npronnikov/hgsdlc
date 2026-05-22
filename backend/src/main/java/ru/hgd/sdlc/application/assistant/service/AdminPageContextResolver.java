package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.auth.port.in.UserManagementQueryUseCase;
import ru.hgd.sdlc.application.auth.result.UserResult;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionQueryUseCase;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.application.team.TeamService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.team.Team;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// USERS is admin-only with an empty-block fallback for non-admins (screen never throws); SETTINGS excludes secrets.
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminPageContextResolver implements PageContextResolver {

    private static final int USERS_TEAMS_CAP = 20;
    private static final int USERS_USERS_CAP = 30;

    private final AuthorizeUseCase authorizationService;
    private final SettingsQueryUseCase settingsQueryUseCase;
    private final ExecutionQueryUseCase executionQueryUseCase;
    private final TeamService teamService;
    private final UserManagementQueryUseCase userManagementQueryUseCase;
    private final ObjectMapper objectMapper;

    @Override
    public boolean supports(AssistantScreen screen) {
        return screen == AssistantScreen.SETTINGS || screen == AssistantScreen.USERS;
    }

    @Override
    public List<AssistantPageContextService.ContextBlock> resolve(AssistantScreen screen, ChatContext context, User user) {
        return switch (screen) {
            case SETTINGS -> settings(user);
            case USERS -> users(user);
            default -> List.of();
        };
    }

    private List<AssistantPageContextService.ContextBlock> settings(User user) {
        authorizationService.requireSettingsView(user);
        SettingsService.RuntimeSettings s = settingsQueryUseCase.getRuntimeSettings(new GetRuntimeSettingsQuery());
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("workspaceRoot", AssistantContextRender.redact(s.workspaceRoot()));
        root.put("codingAgent", s.codingAgent());
        root.put("promptLanguage", s.promptLanguage());
        root.put("aiTimeoutSeconds", s.aiTimeoutSeconds());
        root.put("acpIdleTimeoutSeconds", s.acpIdleTimeoutSeconds());
        root.put("acpMaxLiveProcesses", s.acpMaxLiveProcesses());
        root.put("assistantMaxSessions", s.assistantMaxSessions());
        root.put("assistantCharsPerToken", s.assistantCharsPerToken());
        root.put("assistantStalenessMarginTokens", s.assistantStalenessMarginTokens());
        root.put("allowParallelRuns", s.allowParallelRuns());
        root.put("agentLoginShellEnabled", s.agentLoginShellEnabled());
        root.put("agentSettingsJsonEnabled", s.agentSettingsJsonEnabled());
        if (authorizationService.isPlatformOperator(user)) {
            try {
                AcpRuntimeStatusSnapshot snap = executionQueryUseCase.getAcpProcessesStatus();
                Map<String, Object> acp = new LinkedHashMap<>();
                acp.put("liveProcesses", snap.liveProcesses());
                acp.put("maxLiveProcesses", snap.maxLiveProcesses());
                root.put("acpStatus", acp);
            } catch (RuntimeException ex) {
                log.debug("assistant page-context: acp status failed: {}", ex.toString());
            }
        }
        return List.of(new AssistantPageContextService.ContextBlock("SETTINGS_RUNTIME", "settings", AssistantContextRender.json(objectMapper, root)));
    }

    private List<AssistantPageContextService.ContextBlock> users(User user) {
        try {
            authorizationService.requireUsersManage(user);
        } catch (ForbiddenException ex) {
            return List.of();
        }
        Map<String, Object> root = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> teams = new ArrayList<>();
            int tn = 0;
            for (Team t : teamService.list()) {
                if (t == null || tn >= USERS_TEAMS_CAP) { tn++; continue; }
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("id", t.getId() == null ? null : t.getId().toString());
                tm.put("name", t.getName());
                tm.put("defaultTeam", t.isDefaultTeam());
                tm.put("status", t.getStatus() == null ? null : t.getStatus().name());
                teams.add(tm);
                tn++;
            }
            root.put("teams", teams);
        } catch (RuntimeException ex) {
            log.debug("assistant page-context: teams failed: {}", ex.toString());
        }
        try {
            List<Map<String, Object>> users = new ArrayList<>();
            int un = 0;
            for (UserResult ur : userManagementQueryUseCase.listAll()) {
                if (ur == null || un >= USERS_USERS_CAP) { un++; continue; }
                User u = ur.user();
                if (u == null) { continue; }
                Map<String, Object> um = new LinkedHashMap<>();
                um.put("id", u.getId() == null ? null : u.getId().toString());
                um.put("username", u.getUsername());
                um.put("displayName", u.getDisplayName());
                um.put("globalRole", u.getGlobalRole() == null ? null : u.getGlobalRole().name());
                um.put("teamRole", u.getTeamRole() == null ? null : u.getTeamRole().name());
                um.put("teamId", u.getTeamId() == null ? null : u.getTeamId().toString());
                um.put("enabled", u.isEnabled());
                um.put("createdAt", u.getCreatedAt() == null ? null : u.getCreatedAt().toString());
                users.add(um);
                un++;
            }
            root.put("users", users);
        } catch (RuntimeException ex) {
            log.debug("assistant page-context: users failed: {}", ex.toString());
        }
        if (root.isEmpty()) {
            return List.of();
        }
        return List.of(new AssistantPageContextService.ContextBlock("USERS", "users", AssistantContextRender.json(objectMapper, root)));
    }
}
