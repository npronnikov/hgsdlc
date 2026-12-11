package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.port.in.RunMcpPreflightUseCase;
import ru.hgd.sdlc.application.execution.result.McpRefIssue;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class RunMcpPreflightController {
    private final RunMcpPreflightUseCase preflightService;

    public RunMcpPreflightController(RunMcpPreflightUseCase preflightService) {
        this.preflightService = preflightService;
    }

    @PostMapping("/runs/mcp-preflight")
    public List<McpRefIssue> preflight(@RequestBody Request request,
            @AuthenticationPrincipal User user) {
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        return preflightService.preflight(request.projectId(), request.flowCanonicalName(),
                Boolean.TRUE.equals(request.debugMode()), user);
    }

    public record Request(
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("debug_mode") Boolean debugMode
    ) {}
}
