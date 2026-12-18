package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.settings.FirstRunDefaultModel;
import ru.hgd.sdlc.application.settings.FirstRunSetupQuery;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.UUID;

@RestController
public class FirstRunSetupController {
    private final FirstRunSetupQuery query;
    private final FirstRunDefaultModel defaultModel;

    public FirstRunSetupController(FirstRunSetupQuery query, FirstRunDefaultModel defaultModel) {
        this.query = query;
        this.defaultModel = defaultModel;
    }

    @GetMapping("/api/settings/first-run")
    public StatusResponse getStatus(@AuthenticationPrincipal User user) {
        requireAdmin(user);
        return readStatus();
    }

    @PutMapping("/api/settings/first-run/model")
    public StatusResponse saveDefaultModel(@AuthenticationPrincipal User user, @RequestBody DefaultModelRequest request) {
        requireAdmin(user);
        defaultModel.save(request.checkId(), request.modelId(), user.getUsername());
        return readStatus();
    }

    private static void requireAdmin(User user) {
        if (user == null || !user.hasGlobalRole(GlobalRole.ADMIN)) {
            throw new ForbiddenException("Initial setup requires admin access");
        }
    }

    private StatusResponse readStatus() {
        var status = query.read();
        return new StatusResponse(
                status.scmConfigured(), status.agentConfigured(), status.catalogEmpty(), status.compatibleFlow());
    }

    public record DefaultModelRequest(
            @JsonProperty("check_id") UUID checkId,
            @JsonProperty("model_id") String modelId
    ) {}

    public record StatusResponse(
            @JsonProperty("scm_configured") boolean scmConfigured,
            @JsonProperty("agent_configured") boolean agentConfigured,
            @JsonProperty("catalog_empty") boolean catalogEmpty,
            @JsonProperty("compatible_flow") boolean compatibleFlow
    ) {}
}
