package ru.hgd.sdlc.bootstrap.analytics;

import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
import ru.hgd.sdlc.application.dashboard.port.out.OverviewReadModel;
import ru.hgd.sdlc.application.dashboard.result.OverviewResult;
import ru.hgd.sdlc.application.execution.port.in.GateReadUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewActor;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.Role;

import java.time.Instant;
import java.util.UUID;
import java.util.stream.Collectors;

public class OverviewReadModelAdapter implements OverviewReadModel {
    private final AuthorizationService auth;
    private final ProjectQueries projects;
    private final FlowQueryUseCase flows;
    private final GateReadUseCase gates;

    public OverviewReadModelAdapter(AuthorizationService auth, ProjectQueries projects,
            FlowQueryUseCase flows, GateReadUseCase gates) {
        this.auth = auth;
        this.projects = projects;
        this.flows = flows;
        this.gates = gates;
    }

    @Override public Snapshot read(OverviewActor actor, Instant since, int recentLimit) {
        var user = User.builder().id(actor.id()).username(actor.username()).teamId(actor.teamId())
                .globalRole(actor.globalRole() == null ? null : GlobalRole.valueOf(actor.globalRole()))
                .teamRole(actor.teamRole() == null ? null : TeamRole.valueOf(actor.teamRole()))
                .roles(actor.effectiveRoles().stream().map(Role::valueOf).collect(Collectors.toSet()))
                .enabled(actor.enabled()).build();
        var latestFlows = flows.listLatest();
        var inbox = gates.findGateInbox(user).stream().map(gate -> new Gate(gate.getId(), gate.getRunId(),
                gate.getNodeId(), gate.getGateKind().name(), gate.getStatus().name(), gate.getAssigneeRole(),
                gate.getOpenedAt())).toList();
        var recent = auth.listAccessibleRuns(user, recentLimit);
        var names = projects.findAllById(recent.stream().map(RunEntity::getProjectId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Project::getId, Project::getName));
        var items = recent.stream().map(run -> new OverviewResult.RecentRunItem(run.getId(),
                names.getOrDefault(run.getProjectId(), run.getProjectId().toString()), run.getFlowCanonicalName(),
                run.getStatus().name().toLowerCase(), run.getCreatedAt())).toList();
        return new Snapshot(auth.countAccessibleRunsByStatuses(user, RunStatus.activeStatuses()),
                latestFlows.stream().filter(flow -> flow.getStatus() == FlowStatus.PUBLISHED).count(),
                latestFlows.stream().filter(flow -> flow.getStatus() == FlowStatus.DRAFT).count(),
                auth.countAccessibleAuditEventsSince(user, since),
                auth.countAccessibleRunsByStatusesSince(user, RunStatus.failedStatuses(), since), items, inbox);
    }
}
