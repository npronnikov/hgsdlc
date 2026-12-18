package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.settings.mcp.CreateMcpServerSettingCommand;
import ru.hgd.sdlc.application.settings.mcp.McpServerPreviewResult;
import ru.hgd.sdlc.application.settings.mcp.McpServerPreviewService;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingRecord;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsService;
import ru.hgd.sdlc.application.settings.mcp.RenderMcpServerPreviewCommand;
import ru.hgd.sdlc.application.settings.mcp.UpdateMcpServerSettingCommand;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/settings")
public class McpSettingsController {
    private final AuthorizationService authorizationService;
    private final McpSettingsService mcpSettingsService;
    private final McpServerPreviewService mcpServerPreviewService;

    public McpSettingsController(AuthorizationService authorizationService, McpSettingsService mcpSettingsService,
            McpServerPreviewService mcpServerPreviewService) {
        this.authorizationService = authorizationService;
        this.mcpSettingsService = mcpSettingsService;
        this.mcpServerPreviewService = mcpServerPreviewService;
    }

    @GetMapping("/mcp-servers")
    public List<McpServerSettingResponse> listMcpServers(@AuthenticationPrincipal User user) {
        authorizationService.requireSettingsView(user);
        return mcpSettingsService.list().stream()
                .map(McpServerSettingResponse::from)
                .toList();
    }

    @PostMapping("/mcp-servers")
    public ResponseEntity<McpServerSettingResponse> createMcpServer(
            @RequestBody McpServerSettingRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireMcpSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        McpServerSettingRecord created = mcpSettingsService.create(new CreateMcpServerSettingCommand(
                request.canonicalName(),
                request.description(),
                request.enabled() == null || request.enabled(),
                request.config()
        ), user);
        return ResponseEntity.status(HttpStatus.CREATED).body(McpServerSettingResponse.from(created));
    }

    @PostMapping("/mcp-servers/render-preview")
    public McpServerPreviewResponse renderMcpServerPreview(
            @RequestBody McpServerPreviewRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireMcpSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        return McpServerPreviewResponse.from(mcpServerPreviewService.render(new RenderMcpServerPreviewCommand(
                request.codingAgent(),
                request.canonicalName(),
                request.config()
        )));
    }

    @PutMapping("/mcp-servers/{id}")
    public McpServerSettingResponse updateMcpServer(
            @PathVariable UUID id,
            @RequestBody McpServerSettingRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireMcpSettingsEdit(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        return McpServerSettingResponse.from(mcpSettingsService.update(id, new UpdateMcpServerSettingCommand(
                request.canonicalName(),
                request.description(),
                request.enabled() == null || request.enabled(),
                request.config(),
                request.resourceVersion()
        ), user));
    }

    @PatchMapping("/mcp-servers/{id}/enabled")
    public McpServerSettingResponse setMcpServerEnabled(
            @PathVariable UUID id,
            @RequestBody McpServerEnabledRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireMcpSettingsEdit(user);
        if (request == null || request.enabled() == null) {
            throw new ValidationException("enabled is required");
        }
        return McpServerSettingResponse.from(mcpSettingsService.setEnabled(id, request.enabled(), request.resourceVersion(), user));
    }

    @DeleteMapping("/mcp-servers/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMcpServer(
            @PathVariable UUID id,
            @RequestParam("resource_version") Long resourceVersion,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireMcpSettingsEdit(user);
        mcpSettingsService.delete(id, resourceVersion);
    }

    public record McpServerSettingRequest(
            @JsonProperty("canonical_name") String canonicalName,
            @JsonProperty("description") String description,
            @JsonProperty("enabled") Boolean enabled,
            @JsonProperty("transport") McpTransport transport,
            @JsonProperty("config") JsonNode config,
            @JsonProperty("resource_version") Long resourceVersion
    ) {}

    public record McpServerPreviewRequest(
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("canonical_name") String canonicalName,
            @JsonProperty("config") JsonNode config
    ) {}

    public record McpServerPreviewResponse(
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("format") String format,
            @JsonProperty("path") String path,
            @JsonProperty("content") String content,
            @JsonProperty("additional_cli_args") List<String> additionalCliArgs
    ) {
        static McpServerPreviewResponse from(McpServerPreviewResult result) {
            return new McpServerPreviewResponse(
                    result.codingAgent(),
                    result.format(),
                    result.path(),
                    result.content(),
                    result.additionalCliArgs()
            );
        }
    }

    public record McpServerEnabledRequest(
            @JsonProperty("enabled") Boolean enabled,
            @JsonProperty("resource_version") Long resourceVersion
    ) {}

    public record McpServerSettingResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("canonical_name") String canonicalName,
            @JsonProperty("description") String description,
            @JsonProperty("enabled") boolean enabled,
            @JsonProperty("transport") McpTransport transport,
            @JsonProperty("config") JsonNode config,
            @JsonProperty("required_env") List<String> requiredEnv,
            @JsonProperty("created_by") String createdBy,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_by") String updatedBy,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("resource_version") long resourceVersion,
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("scope") String scope,
            @JsonProperty("shadowed") boolean shadowed
    ) {
        static McpServerSettingResponse from(McpServerSettingRecord record) {
            return from(record, false);
        }

        static McpServerSettingResponse from(McpServerSettingRecord record, boolean shadowed) {
            return new McpServerSettingResponse(
                    record.id(),
                    record.canonicalName(),
                    record.description(),
                    record.enabled(),
                    record.transport(),
                    record.config(),
                    record.requiredEnv(),
                    record.createdBy(),
                    record.createdAt(),
                    record.updatedBy(),
                    record.updatedAt(),
                    record.resourceVersion(),
                    record.projectId(),
                    record.projectId() == null ? "GLOBAL" : "PROJECT",
                    shadowed
            );
        }
    }
}
