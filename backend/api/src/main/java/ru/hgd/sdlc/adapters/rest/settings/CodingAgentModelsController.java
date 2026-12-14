package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CheckState;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CheckStatus;
import ru.hgd.sdlc.application.execution.service.CodingAgentCheckService;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/settings")
public class CodingAgentModelsController {
    private final AuthorizationService authorizationService;
    private final AgentWorkspaceSettings agentSettings;
    private final RunModelResolutionService runModelResolutionService;
    @Autowired(required = false)
    private CodingAgentCheckService checks;

    public CodingAgentModelsController(AuthorizationService authorizationService, AgentWorkspaceSettings agentSettings,
            RunModelResolutionService runModelResolutionService) {
        this.authorizationService = authorizationService;
        this.agentSettings = agentSettings;
        this.runModelResolutionService = runModelResolutionService;
    }

    @GetMapping("/coding-agent/models")
    public CodingAgentModelsResponse getCodingAgentModels(
            @AuthenticationPrincipal User user,
            @RequestParam(value = "coding_agent", required = false) String codingAgent
    ) {
        authorizationService.requireSettingsView(user);
        String agent = codingAgent != null && !codingAgent.isBlank()
                ? codingAgent.trim()
                : agentSettings.getRuntimeCodingAgent();
        if (agent == null || agent.isBlank()) {
            return new CodingAgentModelsResponse(List.of());
        }
        // wf_68069663 #4: coding_agent — пользовательский query-параметр. Пропускаем к ACP-адаптеру
        // только известных платформе агентов: произвольные ключи неограниченно растили кэш каталога
        // моделей, а каждый новый ключ порождал реальный ACP-процесс (spawn-DoS).
        String normalizedAgent = TextUtil.normalize(agent);
        if (!CodingAgents.isSupported(normalizedAgent)) {
            throw new ValidationException("Unsupported coding_agent: " + agent);
        }
        List<CodingAgentModelResponse> models = runModelResolutionService.loadModels(normalizedAgent).stream()
                .map(CodingAgentModelResponse::from)
                .toList();
        return new CodingAgentModelsResponse(models);
    }

    @PostMapping("/coding-agent/check")
    public ResponseEntity<CheckResponse> check(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsEdit(user);
        return ResponseEntity.accepted().body(CheckResponse.from(checks().start()));
    }

    @GetMapping("/coding-agent/check/{checkId}")
    public CheckResponse checkStatus(@AuthenticationPrincipal User user, @PathVariable UUID checkId) {
        authorizationService.requireSettingsView(user);
        return CheckResponse.from(checks().status(checkId));
    }

    private CodingAgentCheckService checks() {
        if (checks == null) {
            throw RunModelException.catalogUnavailable();
        }
        return checks;
    }

    public record CheckResponse(
            @JsonProperty("check_id") UUID checkId,
            @JsonProperty("state") CheckState state,
            @JsonProperty("worker_id") String workerId,
            @JsonProperty("model_count") int modelCount,
            @JsonProperty("error_code") String errorCode
    ) {
        static CheckResponse from(CheckStatus status) {
            return new CheckResponse(status.checkId(), status.state(), status.workerId(), status.modelCount(), status.errorCode());
        }
    }

    public record CodingAgentModelsResponse(
            @JsonProperty("models") List<CodingAgentModelResponse> models
    ) {}

    public record CodingAgentModelResponse(
            @JsonProperty("model_id") String modelId,
            @JsonProperty("name") String name,
            @JsonProperty("description") String description
    ) {
        static CodingAgentModelResponse from(AcpModelInfo model) {
            return new CodingAgentModelResponse(model.modelId(), model.name(), model.description());
        }
    }

}
