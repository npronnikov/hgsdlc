package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.port.in.RunPurgeUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;

@RestController
public class RunPurgeController {
    private final RunPurgeUseCase purge;
    private final AuthorizationService authorization;

    public RunPurgeController(RunPurgeUseCase purge, AuthorizationService authorization) {
        this.purge = purge;
        this.authorization = authorization;
    }

    @PostMapping("/api/runs/purge")
    public RunPurgeResponse purgeRuns(@RequestBody RunPurgeRequest request, @AuthenticationPrincipal User user) {
        authorization.requirePlatformOperator(user, "Run purge is available only to platform operators");
        var result = purge.purgeRunsBefore(new PurgeRunsBeforeCommand(
                request == null ? null : request.deleteBefore(),
                request != null && Boolean.TRUE.equals(request.dryRun()),
                user == null ? "system" : user.getUsername(),
                request != null && Boolean.TRUE.equals(request.includeBenchmarkRuns())));
        return new RunPurgeResponse(result.candidateRunCount(), result.workspaceDirectoryCount(), result.protectedRunCount());
    }

    public record RunPurgeRequest(
            @JsonProperty("delete_before") Instant deleteBefore,
            @JsonProperty("dry_run") Boolean dryRun,
            @JsonProperty("include_benchmark_runs") Boolean includeBenchmarkRuns
    ) {}

    public record RunPurgeResponse(
            @JsonProperty("candidate_run_count") int candidateRunCount,
            @JsonProperty("workspace_directory_count") int workspaceDirectoryCount,
            @JsonProperty("protected_run_count") int protectedRunCount
    ) {}
}
