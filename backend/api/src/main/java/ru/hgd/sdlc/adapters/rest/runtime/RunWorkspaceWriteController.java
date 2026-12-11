package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.port.in.RunFileEditUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@RestController
@RequestMapping("/api")
public class RunWorkspaceWriteController {
    private final RunFileEditUseCase edits;

    public RunWorkspaceWriteController(RunFileEditUseCase edits) {
        this.edits = edits;
    }

    @PutMapping("/runs/{runId}/file")
    public SaveFileResponse saveRunFile(
            @PathVariable UUID runId,
            @RequestParam("path") String path,
            @RequestBody SaveFileRequest request,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        if (request == null || request.content() == null) {
            throw new ValidationException("content is required");
        }
        var result = edits.saveRunFile(
                runId, path, request.content(), request.baseHash(), user, authorization);
        return new SaveFileResponse(result.contentHash());
    }

    public record SaveFileRequest(
            @JsonProperty("content") String content,
            @JsonProperty("base_hash") String baseHash
    ) {}

    public record SaveFileResponse(
            @JsonProperty("hash") String hash
    ) {}
}
