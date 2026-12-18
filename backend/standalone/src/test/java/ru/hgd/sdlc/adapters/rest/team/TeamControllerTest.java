package ru.hgd.sdlc.adapters.rest.team;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class TeamControllerTest extends RuntimeIntegrationTestBase {
    @BeforeEach
    void setUp() {
        resetRuntimeData();
        jdbcTemplate.execute("DELETE FROM user_roles WHERE user_id IN (SELECT id FROM users WHERE username NOT IN ('test', 'admin'))");
        jdbcTemplate.execute("DELETE FROM users WHERE username NOT IN ('test', 'admin')");
        jdbcTemplate.execute("DELETE FROM teams WHERE id <> '00000000-0000-0000-0000-000000000001'");
    }

    @Test
    void adminCanSeeAllTeams() throws Exception {
        createTeam("Other");
        String token = loginAsAdmin();

        mockMvc.perform(get("/api/teams")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.length()").value(2));
    }

    @Test
    void teamMemberSeesOnlyOwnTeam() throws Exception {
        Team ownTeam = teamRepository.findDefaultTeam().orElseThrow();
        createTeam("Other");
        String username = "team_member_teams_" + Instant.now().toEpochMilli();
        createTeamUser(username, "admin", TeamRole.TEAM_MEMBER, ownTeam.getId());
        String token = login(username, "admin");

        mockMvc.perform(get("/api/teams")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(ownTeam.getId().toString()))
                .andExpect(jsonPath("$.data[0].name").value(ownTeam.getName()));
    }
}
