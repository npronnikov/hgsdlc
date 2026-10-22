package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.team.Team;

import java.lang.reflect.Constructor;
import java.lang.reflect.Parameter;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Team Settings RBAC: глобальные операторы (ADMIN, FLOW_CONFIGURATOR) управляют
 * любой командой, PRODUCT_OWNER — только своей, TEAM_MEMBER доступа не имеет.
 * Тестируемые методы используют только TeamRepository, остальные зависимости — моки.
 */
class TeamSettingsAuthorizationTest {

    private TeamRepository teamRepository;
    private AuthorizationService service;
    private final UUID ownTeam = UUID.randomUUID();
    private final UUID otherTeam = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        teamRepository = mock(TeamRepository.class);
        Constructor<AuthorizationService> constructor =
                (Constructor<AuthorizationService>) AuthorizationService.class.getDeclaredConstructors()[0];
        Parameter[] parameters = constructor.getParameters();
        Object[] args = new Object[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            args[i] = TeamRepository.class.isAssignableFrom(parameters[i].getType())
                    ? teamRepository
                    : mock((Class<?>) parameters[i].getType());
        }
        constructor.setAccessible(true);
        service = constructor.newInstance(args);
    }

    private User user(GlobalRole role, UUID teamId) {
        User user = new User();
        ReflectionTestUtils.setField(user, "globalRole", role);
        user.setTeamId(teamId);
        user.setEnabled(true);
        return user;
    }

    @Test
    void adminCanAccessAnyTeam() {
        assertThatCode(() -> service.requireTeamSettingsView(otherTeam, user(GlobalRole.ADMIN, null)))
                .doesNotThrowAnyException();
        assertThatCode(() -> service.requireTeamSettingsEdit(otherTeam, user(GlobalRole.ADMIN, ownTeam)))
                .doesNotThrowAnyException();
    }

    @Test
    void flowConfiguratorIsGlobalOperatorForAnyTeam() {
        // Глобальная роль не привязана к команде: конфигуратор управляет всеми,
        // фильтр по командам в UI выбирает нужную
        assertThatCode(() -> service.requireTeamSettingsEdit(otherTeam, user(GlobalRole.FLOW_CONFIGURATOR, null)))
                .doesNotThrowAnyException();
    }

    @Test
    void productOwnerOnlyOwnTeam() {
        User owner = user(null, ownTeam);
        ReflectionTestUtils.setField(owner, "teamRole", ru.hgd.sdlc.domain.auth.TeamRole.PRODUCT_OWNER);
        assertThatCode(() -> service.requireTeamSettingsEdit(ownTeam, owner))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> service.requireTeamSettingsView(otherTeam, owner))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void teamMemberIsDeniedEvenForOwnTeam() {
        User member = user(null, ownTeam);
        ReflectionTestUtils.setField(member, "teamRole", ru.hgd.sdlc.domain.auth.TeamRole.TEAM_MEMBER);
        assertThatThrownBy(() -> service.requireTeamSettingsView(ownTeam, member))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void rolelessUserIsDenied() {
        assertThatThrownBy(() -> service.requireTeamSettingsView(ownTeam, user(null, ownTeam)))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void manageableTeamsListFollowsRole() {
        when(teamRepository.findAllByOrderByNameAsc()).thenReturn(List.of(
                team(ownTeam), team(otherTeam)));
        when(teamRepository.findById(ownTeam)).thenReturn(Optional.of(team(ownTeam)));

        assertThat(service.listSettingsManageableTeams(user(GlobalRole.ADMIN, null))).hasSize(2);
        assertThat(service.listSettingsManageableTeams(user(GlobalRole.FLOW_CONFIGURATOR, null))).hasSize(2);

        User owner = user(null, ownTeam);
        ReflectionTestUtils.setField(owner, "teamRole", ru.hgd.sdlc.domain.auth.TeamRole.PRODUCT_OWNER);
        assertThat(service.listSettingsManageableTeams(owner))
                .extracting(Team::getId)
                .containsExactly(ownTeam);

        assertThat(service.listSettingsManageableTeams(user(null, ownTeam))).isEmpty();
    }

    private Team team(UUID id) {
        Team team = new Team();
        ReflectionTestUtils.setField(team, "id", id);
        return team;
    }
}
