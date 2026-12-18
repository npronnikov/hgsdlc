package ru.hgd.sdlc.bootstrap.analytics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.analytics.port.out.ProjectAutonomyFacts;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public class ProjectAutonomyFactsAdapter implements ProjectAutonomyFacts {
    private final ProjectQueries projects;
    private final ExecutionRunRepository runs;
    private final ExecutionGateInstanceRepository gateRepository;
    private final ObjectMapper json;

    public ProjectAutonomyFactsAdapter(ProjectQueries projects, ExecutionRunRepository runs,
            ExecutionGateInstanceRepository gateRepository, ObjectMapper json) {
        this.projects = projects;
        this.runs = runs;
        this.gateRepository = gateRepository;
        this.json = json;
    }

    @Override public boolean projectExists(UUID projectId) { return projects.findById(projectId).isPresent(); }

    @Override public List<Run> completed(UUID projectId, Instant from, Instant to) {
        return runs.findCompletedProductionByProjectIdAndFinishedAtBetween(projectId, from, to).stream()
                .map(this::structure).toList();
    }

    @Override public List<Gate> gates(Collection<UUID> runIds) {
        return gateRepository.findByRunIdInOrderByOpenedAtDesc(runIds).stream().map(gate -> new Gate(gate.getRunId(),
                gate.getGateKind().name(), gate.getStatus().name(), gate.getOpenedAt(), gate.getClosedAt())).toList();
    }

    private Run structure(RunEntity run) {
        int total = 0;
        int inputs = 0;
        int approvals = 0;
        String snapshot = run.getFlowSnapshotJson();
        if (snapshot != null && !snapshot.isBlank()) {
            try {
                JsonNode nodes = json.readTree(snapshot).path("nodes");
                if (nodes.isArray()) {
                    for (JsonNode node : nodes) {
                        total++;
                        String kind = kind(node);
                        if (NodeKind.HUMAN_INPUT.equals(kind)) inputs++;
                        else if (NodeKind.HUMAN_APPROVAL.equals(kind)) approvals++;
                    }
                }
            } catch (Exception malformed) {
                total = inputs = approvals = 0;
            }
        }
        return new Run(run.getId(), run.getFlowCanonicalName(), run.getGateMode() != RunGateMode.REQUIRE_ALL_GATES,
                total, inputs, approvals);
    }

    private String kind(JsonNode node) {
        for (String field : List.of("type", "node_kind", "gate_kind")) {
            String value = node.path(field).asText(null);
            if (value != null) {
                String normalized = value.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
                if (!normalized.isBlank()) return normalized;
            }
        }
        return null;
    }
}
