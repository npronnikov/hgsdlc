package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpSecretBinding;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class McpDiagnosticsService implements DiagnoseMcpServer {
    private static final Duration CHECK_TIMEOUT = Duration.ofSeconds(20);
    private static final Set<String> PROJECT_HTTP_FIELDS = Set.of("type", "url", "auth", "timeout",
            "startup_timeout_sec", "tool_timeout_sec", "description", "enabled", "disabled");
    private static final Pattern AGENT_SUBSTITUTION = Pattern.compile("\\$\\{|\\{(?:env|file):");

    private final AuthorizationService authorization;
    private final McpServerSettingsRepository servers;
    private final McpServerSecretRepository secrets;
    private final McpSettingsValidator validator;
    private final ObjectMapper mapper;
    private final McpDiagnosticsPort diagnostics;
    private final AtomicBoolean busy = new AtomicBoolean();

    @Override
    public McpDiagnosticResult diagnose(User actor, UUID projectId, DiagnoseMcpServerCommand command) {
        if (projectId == null) authorization.requireMcpSettingsEdit(actor);
        else authorization.requireProjectMcpManage(projectId, actor);
        if (command == null) throw new ValidationException("Request body is required");
        if (command.approveForThisCheck()) authorization.requireMcpSettingsEdit(actor);
        if (!busy.compareAndSet(false, true)) return McpDiagnosticResult.failure("BUSY", null);
        try {
            return check(actor, projectId, command);
        } finally {
            busy.set(false);
        }
    }

    private McpDiagnosticResult check(User actor, UUID projectId, DiagnoseMcpServerCommand command) {
        McpServerSettingEntity server = command.serverId() == null ? null : servers.findById(command.serverId())
                .filter(s -> Objects.equals(s.getProjectId(), projectId))
                .orElseThrow(() -> new NotFoundException("MCP server not found"));
        try {
            ObjectNode renderedConfig = validator.validate(command.canonicalName(), command.config());
            var transport = validator.resolveTransport(renderedConfig);
            boolean admin = actor.hasGlobalRole(GlobalRole.ADMIN);
            if (transport == McpTransport.STDIO) {
                if (projectId != null) authorization.requireMcpSettingsEdit(actor);
                String cwd = renderedConfig.at("/connection/cwd").asText("${PROJECT_ROOT}");
                if (!cwd.equals("${PROJECT_ROOT}") && !cwd.equals("${PROJECT_ROOT}/")) {
                    return McpDiagnosticResult.failure("UNSUPPORTED", "UNSUPPORTED_CWD");
                }
            }
            McpSavedSecrets.requireSingleUrl(renderedConfig);
            String canonicalName = renderedConfig.get("server_name").asText();
            if (transport == McpTransport.HTTP) {
                // Older forms retained STDIO cwd after switching to HTTP.
                ((ObjectNode) renderedConfig.get("connection")).remove(List.of("cwd", "httpUrl"));
            }
            JsonNode stored = server == null ? null : mapper.readTree(server.getConfigJson());
            var savedSecrets = new McpSavedSecrets(command.serverId(), stored, renderedConfig, secrets);
            Map<String, String> environment = new LinkedHashMap<>();
            for (var binding : McpSecretBinding.from(canonicalName, renderedConfig)) {
                JsonNode inline = ((ObjectNode) binding.value()).remove("value");
                if (!binding.appliesTo(transport)) continue;
                String value = inline == null ? "" : inline.asText("");
                if (value.isBlank()) value = savedSecrets.require(binding);
                String previous = environment.putIfAbsent(binding.environmentName(), value);
                if (previous != null && !previous.equals(value)) {
                    throw new McpValidationException("ENV_CONFLICT");
                }
            }
            if (!admin && projectId != null && transport == McpTransport.HTTP) validateProjectEndpoint(renderedConfig);
            var setting = new McpRunSnapshot.Setting(transport, renderedConfig, List.copyOf(environment.keySet()));
            return diagnostics.diagnose(canonicalName, setting, environment, admin, command.approveForThisCheck(), CHECK_TIMEOUT);
        } catch (McpValidationException e) {
            return McpDiagnosticResult.failure("CONFIGURATION", e.code());
        } catch (ValidationException e) {
            return McpDiagnosticResult.invalidConfig("Invalid MCP configuration: " + e.getMessage());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return McpDiagnosticResult.invalidConfig("Stored MCP configuration is invalid");
        }
    }

    // Vendor-specific connection options and substitutions can run commands or read host files.
    private void validateProjectEndpoint(JsonNode config) {
        var connection = config.path("connection");
        var fields = connection.fieldNames();
        while (fields.hasNext()) {
            if (!PROJECT_HTTP_FIELDS.contains(fields.next())) {
                throw new McpValidationException("ADMIN_REQUIRED");
            }
        }
        String url = connection.path("url").asText();
        if (!(url.startsWith("http://") || url.startsWith("https://"))) {
            throw new McpValidationException("INVALID_URL");
        }
        // The description is metadata and is not needed to connect. Qwen expands even metadata.
        if (connection.path("description").asText().contains("$")) ((ObjectNode) connection).remove("description");
        if (AGENT_SUBSTITUTION.matcher(config.toString()).find()) {
            throw new McpValidationException("ADMIN_REQUIRED");
        }
    }
}
