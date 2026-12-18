package ru.hgd.sdlc.application.auth;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.auth.result.RoleCatalogResult;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service("roleCatalogService")
public class RoleCatalogService {
    private final AuthorizationService authorization;

    public RoleCatalogService(AuthorizationService authorization) {
        this.authorization = authorization;
    }

    public RoleCatalogResult catalog(User actor, Locale locale) {
        authorization.requireCatalogView(actor);
        boolean russian = locale != null && "ru".equals(locale.getLanguage());
        List<RoleCatalogResult.Descriptor> roles = new ArrayList<>();
        for (GlobalRole role : GlobalRole.values()) {
            roles.add(new RoleCatalogResult.Descriptor(role.name(), "global", role.label(russian),
                    role.color(), role.category()));
        }
        for (TeamRole role : TeamRole.values()) {
            roles.add(new RoleCatalogResult.Descriptor(role.name(), "team", role.label(russian),
                    role.color(), role.category()));
        }
        List<String> globalRoles = Arrays.stream(GlobalRole.values()).map(Enum::name).toList();
        List<String> teamRoles = Arrays.stream(TeamRole.values()).map(Enum::name).toList();
        // Аудитор не участвует в гейтах: назначать ему ввод или согласование нельзя
        List<String> humanInputRoles = roles.stream()
                .map(RoleCatalogResult.Descriptor::id)
                .filter(id -> !GlobalRole.AUDITOR.name().equals(id))
                .toList();
        return new RoleCatalogResult(List.copyOf(roles), Map.of(
                "global_roles", globalRoles, "team_roles", teamRoles,
                "approval_assignees", teamRoles, "approval_reviewers", teamRoles,
                "human_input_roles", humanInputRoles),
                Map.of("approval_assignee", RoleAssignments.DEFAULT_APPROVAL_ASSIGNEE.name(),
                        "approval_assignee_roles", RoleAssignments.DEFAULT_APPROVAL_ASSIGNEES.stream().map(Enum::name).toList(),
                        "human_input_roles", RoleAssignments.DEFAULT_INPUT_ROLES),
                Map.of("reviewers_exclude_assignee", true));
    }
}
