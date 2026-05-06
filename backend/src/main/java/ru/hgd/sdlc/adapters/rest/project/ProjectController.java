package ru.hgd.sdlc.adapters.rest.project;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.execution.port.in.ExecutionListUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectCommandUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectQueryUseCase;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/projects")
public class ProjectController {
    private final ProjectQueryUseCase projectQueryUseCase;
    private final ProjectCommandUseCase projectCommandUseCase;
    private final ExecutionListUseCase executionListUseCase;
    private final ProjectRestMapper mapper;

    public ProjectController(
            ProjectQueryUseCase projectQueryUseCase,
            ProjectCommandUseCase projectCommandUseCase,
            ExecutionListUseCase executionListUseCase,
            ProjectRestMapper mapper
    ) {
        this.projectQueryUseCase = projectQueryUseCase;
        this.projectCommandUseCase = projectCommandUseCase;
        this.executionListUseCase = executionListUseCase;
        this.mapper = mapper;
    }

    @GetMapping
    public List<ProjectSummaryResponse> list() {
        return projectQueryUseCase.list(mapper.toListProjectsQuery()).stream()
                .map(mapper::toProjectSummaryResponse)
                .toList();
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR','PRODUCT_OWNER')")
    public ProjectResponse create(@RequestBody ProjectCreateRequest request) {
        return mapper.toProjectResponse(projectCommandUseCase.create(mapper.toCreateProjectCommand(request)));
    }

    @GetMapping("/{projectId}")
    public ProjectResponse get(@PathVariable UUID projectId) {
        return mapper.toProjectResponse(projectQueryUseCase.get(mapper.toGetProjectQuery(projectId)));
    }

    @PatchMapping("/{projectId}")
    public ProjectResponse update(
            @PathVariable UUID projectId,
            @RequestBody ProjectUpdateRequest request
    ) {
        return mapper.toProjectResponse(projectCommandUseCase.update(mapper.toUpdateProjectCommand(projectId, request)));
    }

    @PostMapping("/{projectId}/archive")
    public ProjectResponse archive(@PathVariable UUID projectId) {
        return mapper.toProjectResponse(projectCommandUseCase.archive(mapper.toArchiveProjectCommand(projectId)));
    }

    @DeleteMapping("/{projectId}")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR','PRODUCT_OWNER')")
    public ResponseEntity<Void> delete(@PathVariable UUID projectId) {
        projectCommandUseCase.delete(mapper.toDeleteProjectCommand(projectId));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{projectId}/runs")
    public List<RunSummaryResponse> runs(
            @PathVariable UUID projectId,
            @RequestParam(name = "limit", defaultValue = "10") int limit
    ) {
        projectQueryUseCase.get(mapper.toGetProjectQuery(projectId));
        return executionListUseCase.findRunsByProject(projectId, limit).stream()
                .map((run) -> new RunSummaryResponse(
                        run.getId(),
                        run.getStatus().name().toLowerCase(),
                        run.getFlowCanonicalName(),
                        run.getCreatedAt()
                ))
                .toList();
    }
}
