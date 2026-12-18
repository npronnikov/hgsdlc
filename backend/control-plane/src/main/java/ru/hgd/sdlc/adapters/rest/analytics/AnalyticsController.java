package ru.hgd.sdlc.adapters.rest.analytics;

import org.springframework.web.bind.annotation.*;

import ru.hgd.sdlc.application.analytics.port.in.TeamAnalyticsQueryUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectAutonomyQueryUseCase;
import ru.hgd.sdlc.application.project.query.GetProjectAutonomyQuery;
import java.util.UUID;

@RestController
@RequestMapping("/api/analytics")
public class AnalyticsController {
    private final TeamAnalyticsQueryUseCase analytics;
    private final ProjectAutonomyQueryUseCase projectAutonomy;
    private final AnalyticsRestMapper mapper;

    public AnalyticsController(TeamAnalyticsQueryUseCase analytics, ProjectAutonomyQueryUseCase projectAutonomy,
            AnalyticsRestMapper mapper) {
        this.analytics = analytics;
        this.projectAutonomy = projectAutonomy;
        this.mapper = mapper;
    }

    @GetMapping("/options")
    public TeamAnalyticsResponse.Options options() {
        return mapper.toResponse(analytics.options());
    }

    @GetMapping("/teams")
    public TeamAnalyticsResponse teams(
            @RequestParam(defaultValue = "30d") String period,
            @RequestParam(name = "team_id", required = false) UUID teamId,
            @RequestParam(name = "project_id", required = false) UUID projectId) {
        return mapper.toResponse(analytics.teams(period, teamId, projectId));
    }

    @GetMapping("/members/runs")
    public TeamAnalyticsResponse.MemberRuns memberRuns(
            @RequestParam(defaultValue = "30d") String period,
            @RequestParam(name = "team_id") UUID teamId,
            @RequestParam(name = "project_id", required = false) UUID projectId,
            @RequestParam String username) {
        return mapper.toResponse(analytics.memberRuns(period, teamId, projectId, username));
    }

    @GetMapping("/projects/{projectId}/autonomy")
    public ProjectAutonomyResponse autonomy(
            @PathVariable UUID projectId,
            @RequestParam(name = "period", defaultValue = "30d") String period
    ) {
        return mapper.toProjectAutonomyResponse(
                projectAutonomy.getAutonomy(new GetProjectAutonomyQuery(projectId, period))
        );
    }
}
