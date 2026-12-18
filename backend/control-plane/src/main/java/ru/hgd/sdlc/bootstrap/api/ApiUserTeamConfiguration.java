package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.auth.UserManagementController;
import ru.hgd.sdlc.adapters.rest.auth.UserManagementRestMapper;
import ru.hgd.sdlc.adapters.rest.settings.ApiKeySettingsController;
import ru.hgd.sdlc.adapters.rest.team.AdminTeamController;
import ru.hgd.sdlc.adapters.rest.team.TeamController;
import ru.hgd.sdlc.application.auth.UserAccountPolicy;
import ru.hgd.sdlc.application.auth.UserManagementService;
import ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrap;
import ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrapService;
import ru.hgd.sdlc.application.auth.initialize.PasswordSecretReader;
import ru.hgd.sdlc.application.auth.initialize.SeedUserInitializer;
import ru.hgd.sdlc.application.team.TeamService;

@Import({UserAccountPolicy.class, InitialAdminBootstrap.class, InitialAdminBootstrapService.class,
        PasswordSecretReader.class, SeedUserInitializer.class,
        UserManagementController.class, UserManagementRestMapper.class, UserManagementService.class,
        AdminTeamController.class, TeamController.class, TeamService.class, ApiKeySettingsController.class})
class ApiUserTeamConfiguration {
}
