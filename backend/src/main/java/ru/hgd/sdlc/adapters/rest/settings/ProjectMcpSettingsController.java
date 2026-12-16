package ru.hgd.sdlc.adapters.rest.settings;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.settings.mcp.CreateMcpServerSettingCommand;
import ru.hgd.sdlc.application.settings.mcp.McpConnectionCheckResult;
import ru.hgd.sdlc.application.settings.mcp.McpConnectionTestService;
import ru.hgd.sdlc.application.settings.mcp.McpServerPreviewService;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingRecord;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsService;
import ru.hgd.sdlc.application.settings.mcp.RenderMcpServerPreviewCommand;
import ru.hgd.sdlc.application.settings.mcp.UpdateMcpServerSettingCommand;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/projects/{projectId}/mcp-servers")
@RequiredArgsConstructor
public class ProjectMcpSettingsController {
    private final AuthorizationService authorizationService;
    private final McpSettingsService settingsService;
    private final McpServerPreviewService previewService;
    private final McpConnectionTestService connectionTestService;

    @GetMapping
    public List<SettingsController.McpServerSettingResponse> list(
            @PathVariable UUID projectId, @AuthenticationPrincipal User user) {
        authorizationService.requireProjectView(projectId, user);
        List<McpServerSettingRecord> records = settingsService.listForProject(projectId);
        Set<String> projectNames = records.stream()
                .filter(record -> projectId.equals(record.projectId()))
                .map(McpServerSettingRecord::canonicalName)
                .collect(Collectors.toSet());
        return records.stream()
                .map(record -> SettingsController.McpServerSettingResponse.from(
                        record, record.projectId() == null && projectNames.contains(record.canonicalName())))
                .toList();
    }

    @PostMapping
    public ResponseEntity<SettingsController.McpServerSettingResponse> create(
            @PathVariable UUID projectId,
            @RequestBody SettingsController.McpServerSettingRequest request,
            @AuthenticationPrincipal User user) {
        authorizationService.requireProjectMcpManage(projectId, user);
        requireBody(request);
        var created = settingsService.create(projectId, new CreateMcpServerSettingCommand(
                request.canonicalName(), request.description(),
                request.enabled() == null || request.enabled(), request.config()), user);
        return ResponseEntity.status(HttpStatus.CREATED).body(SettingsController.McpServerSettingResponse.from(created));
    }

    @PostMapping("/render-preview")
    public SettingsController.McpServerPreviewResponse preview(
            @PathVariable UUID projectId,
            @RequestBody SettingsController.McpServerPreviewRequest request,
            @AuthenticationPrincipal User user) {
        authorizationService.requireProjectMcpManage(projectId, user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        return SettingsController.McpServerPreviewResponse.from(previewService.render(
                new RenderMcpServerPreviewCommand(request.codingAgent(), request.canonicalName(), request.config())));
    }

    @PostMapping("/test-connection")
    public SettingsController.McpConnectionTestResponse testConnection(
            @PathVariable UUID projectId,
            @RequestBody SettingsController.McpConnectionTestRequest request,
            @AuthenticationPrincipal User user) {
        authorizationService.requireProjectMcpManage(projectId, user);
        requireBody(request);
        McpConnectionCheckResult result = connectionTestService.test(
                request.canonicalName(), request.config(), request.serverId(), projectId);
        return SettingsController.McpConnectionTestResponse.from(result);
    }

    @PutMapping("/{id}")
    public SettingsController.McpServerSettingResponse update(
            @PathVariable UUID projectId, @PathVariable UUID id,
            @RequestBody SettingsController.McpServerSettingRequest request,
            @AuthenticationPrincipal User user) {
        authorizationService.requireProjectMcpManage(projectId, user);
        requireBody(request);
        return SettingsController.McpServerSettingResponse.from(settingsService.update(projectId, id,
                new UpdateMcpServerSettingCommand(request.canonicalName(), request.description(),
                        request.enabled() == null || request.enabled(), request.config(), request.resourceVersion()), user));
    }

    @PatchMapping("/{id}/enabled")
    public SettingsController.McpServerSettingResponse setEnabled(
            @PathVariable UUID projectId, @PathVariable UUID id,
            @RequestBody SettingsController.McpServerEnabledRequest request,
            @AuthenticationPrincipal User user) {
        authorizationService.requireProjectMcpManage(projectId, user);
        if (request == null || request.enabled() == null) {
            throw new ValidationException("enabled is required");
        }
        return SettingsController.McpServerSettingResponse.from(settingsService.setEnabled(
                projectId, id, request.enabled(), request.resourceVersion(), user));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID projectId, @PathVariable UUID id,
            @RequestParam("resource_version") Long resourceVersion,
            @AuthenticationPrincipal User user) {
        authorizationService.requireProjectMcpManage(projectId, user);
        settingsService.delete(projectId, id, resourceVersion);
    }

    private void requireBody(Object request) {
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
    }
}
