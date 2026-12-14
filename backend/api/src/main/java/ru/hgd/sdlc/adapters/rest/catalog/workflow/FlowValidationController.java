package ru.hgd.sdlc.adapters.rest.catalog.workflow;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidationService;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowValidationResult;
import ru.hgd.sdlc.domain.auth.User;

@RestController
@RequestMapping("/api/flows")
public class FlowValidationController {
    private final FlowValidationService validation;
    private final AuthorizeUseCase authorization;

    public FlowValidationController(FlowValidationService validation, AuthorizeUseCase authorization) {
        this.validation = validation;
        this.authorization = authorization;
    }

    @PostMapping("/validate")
    public FlowValidationResult validate(
            @Valid @RequestBody FlowValidationRequest request,
            @AuthenticationPrincipal User user) {
        authorization.requireCatalogView(user);
        return validation.validate(request.flowYaml());
    }

    public record FlowValidationRequest(
            @JsonProperty("flow_yaml") @NotBlank String flowYaml) {}
}
