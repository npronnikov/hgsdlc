package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.port.in.CatalogRepairUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsCommandUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.query.GetRuntimeAgentCommandQuery;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    private final SettingsQueryUseCase settingsQueryUseCase;
    private final SettingsCommandUseCase settingsCommandUseCase;
    private final CatalogRepairUseCase catalogRepairUseCase;
    private final SettingsRestMapper mapper;

    public SettingsController(
            SettingsQueryUseCase settingsQueryUseCase,
            SettingsCommandUseCase settingsCommandUseCase,
            CatalogRepairUseCase catalogRepairUseCase,
            SettingsRestMapper mapper
    ) {
        this.settingsQueryUseCase = settingsQueryUseCase;
        this.settingsCommandUseCase = settingsCommandUseCase;
        this.catalogRepairUseCase = catalogRepairUseCase;
        this.mapper = mapper;
    }

    @GetMapping("/runtime")
    public RuntimeSettingsResponse getRuntimeSettings() {
        SettingsService.RuntimeSettings settings = settingsQueryUseCase.getRuntimeSettings(new GetRuntimeSettingsQuery());
        return mapper.toRuntimeSettingsResponse(settings);
    }

    @GetMapping("/publish-modes")
    public PublishModesResponse getAvailablePublishModes(
            @RequestParam(value = "context", required = false) String context
    ) {
        return mapper.toPublishModesResponse(settingsQueryUseCase.listAvailablePublishModes(
                mapper.toListPublishModesQuery(context)
        ));
    }

    @GetMapping("/runtime/agent-command")
    public AgentCommandResponse getRuntimeAgentCommand(
            @RequestParam("coding_agent") String codingAgent
    ) {
        return mapper.toAgentCommandResponse(settingsQueryUseCase.getRuntimeAgentCommand(
                new GetRuntimeAgentCommandQuery(codingAgent)
        ));
    }

    @PutMapping("/runtime")
    public ResponseEntity<RuntimeSettingsResponse> updateRuntimeSettings(
            @RequestBody RuntimeSettingsRequest request,
            @AuthenticationPrincipal User user
    ) {
        if (request == null || request.workspaceRoot() == null || request.workspaceRoot().isBlank()) {
            throw new ValidationException("workspace_root is required");
        }
        if (request.codingAgent() == null || request.codingAgent().isBlank()) {
            throw new ValidationException("coding_agent is required");
        }
        if (request.aiTimeoutSeconds() == null) {
            throw new ValidationException("ai_timeout_seconds is required");
        }
        String resolvedAgentLaunchCommand = (request.agentLaunchCommand() == null || request.agentLaunchCommand().isBlank())
                ? settingsQueryUseCase.getRuntimeAgentCommand(new GetRuntimeAgentCommandQuery(request.codingAgent())).agentLaunchCommand()
                : request.agentLaunchCommand();
        String resolvedAgentInitCommand = (request.agentInitCommand() == null || request.agentInitCommand().isBlank())
                ? settingsQueryUseCase.getRuntimeAgentCommand(new GetRuntimeAgentCommandQuery(request.codingAgent())).agentInitCommand()
                : request.agentInitCommand();
        SettingsService.RuntimeSettings updated = settingsCommandUseCase.updateRuntimeSettings(
                mapper.toUpdateRuntimeSettingsCommand(
                        request,
                        user == null ? "system" : user.getUsername(),
                        resolvedAgentLaunchCommand,
                        resolvedAgentInitCommand
                )
        );
        return ResponseEntity.status(HttpStatus.OK).body(mapper.toRuntimeSettingsResponse(updated));
    }

    @PutMapping("/catalog")
    public ResponseEntity<RuntimeSettingsResponse> updateCatalogSettings(
            @RequestBody CatalogSettingsRequest request,
            @AuthenticationPrincipal User user
    ) {
        SettingsService.RuntimeSettings updated = settingsCommandUseCase.updateCatalogSettings(
                mapper.toUpdateCatalogSettingsCommand(request, user == null ? "system" : user.getUsername())
        );
        return ResponseEntity.status(HttpStatus.OK).body(mapper.toRuntimeSettingsResponse(updated));
    }

    @PutMapping("/catalog/repair")
    public ResponseEntity<RepairResponse> repairCatalog(
            @RequestBody(required = false) RepairRequest request,
            @AuthenticationPrincipal User user
    ) {
        return ResponseEntity.status(HttpStatus.OK).body(mapper.toRepairResponse(catalogRepairUseCase.repairCatalog(
                mapper.toRepairCatalogCommand(user == null ? "system" : user.getUsername(), request)
        )));
    }

    // ---- Request / Response types ----

    public record RuntimeSettingsRequest(
            @JsonProperty("workspace_root") String workspaceRoot,
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("ai_timeout_seconds") Integer aiTimeoutSeconds,
            @JsonProperty("allow_parallel_runs") Boolean allowParallelRuns,
            @JsonProperty("prompt_language") String promptLanguage,
            @JsonProperty("agent_launch_command") String agentLaunchCommand,
            @JsonProperty("agent_init_command") String agentInitCommand,
            @JsonProperty("auto_init_when_no_rule") Boolean autoInitWhenNoRule,
            @JsonProperty("agent_settings_json") String agentSettingsJson,
            @JsonProperty("agent_settings_json_enabled") Boolean agentSettingsJsonEnabled
    ) {}

    public record RuntimeSettingsResponse(
            @JsonProperty("workspace_root") String workspaceRoot,
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("ai_timeout_seconds") int aiTimeoutSeconds,
            @JsonProperty("allow_parallel_runs") boolean allowParallelRuns,
            @JsonProperty("prompt_language") String promptLanguage,
            @JsonProperty("agent_launch_command") String agentLaunchCommand,
            @JsonProperty("agent_init_command") String agentInitCommand,
            @JsonProperty("auto_init_when_no_rule") boolean autoInitWhenNoRule,
            @JsonProperty("agent_settings_json") String agentSettingsJson,
            @JsonProperty("agent_settings_json_template") String agentSettingsJsonTemplate,
            @JsonProperty("agent_settings_json_enabled") boolean agentSettingsJsonEnabled,
            @JsonProperty("catalog_repo_url") String catalogRepoUrl,
            @JsonProperty("catalog_default_branch") String catalogDefaultBranch,
            @JsonProperty("catalog_verify_checksum") boolean catalogVerifyChecksum,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("git_ssh_private_key") String gitSshPrivateKey,
            @JsonProperty("git_ssh_public_key") String gitSshPublicKey,
            @JsonProperty("git_ssh_passphrase") String gitSshPassphrase,
            @JsonProperty("git_certificate") String gitCertificate,
            @JsonProperty("git_certificate_key") String gitCertificateKey,
            @JsonProperty("git_username") String gitUsername,
            @JsonProperty("scm_provider") String scmProvider,
            @JsonProperty("scm_api_base_url") String scmApiBaseUrl,
            @JsonProperty("scm_api_token") String scmApiToken,
            @JsonProperty("local_git_username") String localGitUsername,
            @JsonProperty("local_git_email") String localGitEmail,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("updated_by") String updatedBy
    ) {}

    public record AgentCommandResponse(
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("agent_launch_command") String agentLaunchCommand,
            @JsonProperty("agent_init_command") String agentInitCommand,
            @JsonProperty("auto_init_when_no_rule") boolean autoInitWhenNoRule,
            @JsonProperty("agent_settings_json") String agentSettingsJson,
            @JsonProperty("agent_settings_json_template") String agentSettingsJsonTemplate,
            @JsonProperty("agent_settings_json_enabled") boolean agentSettingsJsonEnabled
    ) {}

    public record PublishModesResponse(
            @JsonProperty("options") List<PublishModeOptionResponse> options
    ) {}

    public record PublishModeOptionResponse(
            @JsonProperty("value") String value,
            @JsonProperty("label") String label
    ) {}

    public record CatalogSettingsRequest(
            @JsonProperty("catalog_repo_url") String catalogRepoUrl,
            @JsonProperty("catalog_default_branch") String catalogDefaultBranch,
            @JsonProperty("catalog_verify_checksum") Boolean catalogVerifyChecksum,
            @JsonProperty("publish_mode") String publishMode,
            @JsonProperty("git_ssh_private_key") String gitSshPrivateKey,
            @JsonProperty("git_ssh_public_key") String gitSshPublicKey,
            @JsonProperty("git_ssh_passphrase") String gitSshPassphrase,
            @JsonProperty("git_certificate") String gitCertificate,
            @JsonProperty("git_certificate_key") String gitCertificateKey,
            @JsonProperty("git_username") String gitUsername,
            @JsonProperty("git_password_or_pat") String gitPasswordOrPat,
            @JsonProperty("scm_provider") String scmProvider,
            @JsonProperty("scm_api_base_url") String scmApiBaseUrl,
            @JsonProperty("scm_api_token") String scmApiToken,
            @JsonProperty("local_git_username") String localGitUsername,
            @JsonProperty("local_git_email") String localGitEmail
    ) {}

    public record RepairResponse(
            @JsonProperty("status") String status,
            @JsonProperty("message") String message,
            @JsonProperty("started_at") Instant startedAt,
            @JsonProperty("finished_at") Instant finishedAt,
            @JsonProperty("mode") String mode,
            @JsonProperty("requested_by") String requestedBy,
            @JsonProperty("scanned_rules") int scannedRules,
            @JsonProperty("scanned_skills") int scannedSkills,
            @JsonProperty("scanned_flows") int scannedFlows,
            @JsonProperty("inserted") int inserted,
            @JsonProperty("updated") int updated,
            @JsonProperty("skipped") int skipped,
            @JsonProperty("errors") List<RepairErrorItem> errors
    ) {}

    public record RepairRequest(
            @JsonProperty("mode") String mode
    ) {}

    public record RepairErrorItem(
            @JsonProperty("path") String path,
            @JsonProperty("message") String message
    ) {}
}
