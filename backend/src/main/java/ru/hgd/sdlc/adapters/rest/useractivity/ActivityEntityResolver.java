package ru.hgd.sdlc.adapters.rest.useractivity;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

import java.util.Optional;
import java.util.UUID;

/**
 * Название и проект сущности для события журнала. Событие переживает удаление сущности, а
 * читатель журнала не должен идти за названием в справочник: название снимается в момент события.
 * Ошибка или отсутствие сущности не мешает записи — тогда в событии остаётся идентификатор.
 */
@Component
public class ActivityEntityResolver {

    /** {@code title} — название в бизнес-терминах; {@code projectId} — проект, к которому относится сущность. */
    public record Reference(String title, UUID projectId) {
    }

    private final ExecutionRunRepository runs;
    private final ExecutionRunScheduleRepository schedules;
    private final ExecutionGateInstanceRepository gates;
    private final ProjectRepository projects;

    public ActivityEntityResolver(ExecutionRunRepository runs,
                                 ExecutionRunScheduleRepository schedules,
                                 ExecutionGateInstanceRepository gates,
                                 ProjectRepository projects) {
        this.runs = runs;
        this.schedules = schedules;
        this.gates = gates;
        this.projects = projects;
    }

    public Optional<Reference> resolve(String entityType, String entityId) {
        if (entityType == null || entityId == null || entityId.isBlank()) {
            return Optional.empty();
        }
        UUID id = parse(entityId);
        if (id == null) {
            return Optional.empty();
        }
        return switch (entityType) {
            case "run" -> runs.findById(id).map(this::ofRun);
            case "run_schedule" -> schedules.findById(id).map(schedule -> new Reference(
                    schedule.getFlowCanonicalName(), schedule.getProjectId()));
            case "gate" -> gates.findRunIdByGateId(id).flatMap(runs::findById).map(this::ofRun);
            case "project" -> projects.findById(id).map(project -> new Reference(project.getName(), id));
            default -> Optional.empty();
        };
    }

    private Reference ofRun(RunEntity run) {
        return new Reference(run.getFlowCanonicalName(), run.getProjectId());
    }

    private static UUID parse(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
