package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.application.execution.mcp.McpEnvironmentNameUtil;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.concurrent.Semaphore;

@Service
@RequiredArgsConstructor
public class McpDiagnosticsService {
    private static final Set<String> PROJECT_HTTP_FIELDS = Set.of("type", "url", "auth", "timeout",
            "startup_timeout_sec", "tool_timeout_sec", "description", "enabled", "disabled");
    private static final Pattern AGENT_SUBSTITUTION = Pattern.compile("\\$[a-zA-Z_{]|\\{(?:env|file):");

    private final AuthorizationService authorization;
    private final McpServerSettingsRepository servers;
    private final McpServerSecretRepository secrets;
    private final McpSettingsValidator validator;
    private final ObjectMapper mapper;
    private final McpDiagnosticsPort diagnostics;
    private final Semaphore slots = new Semaphore(4);

    public McpDiagnosticResult diagnose(User actor, UUID projectId, DiagnoseMcpServerCommand command) {
        if (projectId == null) authorization.requireMcpSettingsEdit(actor);
        else authorization.requireProjectMcpManage(projectId, actor);
        if (command == null) throw new ValidationException("Request body is required");
        if (command.approveForThisCheck()) authorization.requireMcpSettingsEdit(actor);
        McpServerSettingEntity server = command.serverId() == null ? null : servers.findById(command.serverId())
                .filter(s -> Objects.equals(s.getProjectId(), projectId) || (projectId != null && s.getProjectId() == null))
                .orElseThrow(() -> new NotFoundException("MCP server not found"));
        try {
            // Project managers can diagnose an inherited global configuration, but cannot
            // redirect its credentials to a caller-supplied endpoint or local command.
            boolean inherited = server != null && projectId != null && server.getProjectId() == null;
            JsonNode config = inherited ? mapper.readTree(server.getConfigJson()) : command.config();
            String name = inherited ? server.getCanonicalName() : command.canonicalName();
            if (inherited && command.approveForThisCheck()
                    && (!Objects.equals(name, command.canonicalName()) || !config.equals(command.config()))) {
                return McpDiagnosticResult.failure("CONFIGURATION", "Inherited MCP settings changed. Reopen the server before approving.");
            }
            validator.validate(name, config);
            McpTransport transport = validator.resolveTransport(config);
            String canonicalName = name.trim().toLowerCase(Locale.ROOT);
            ObjectNode renderedConfig = config.deepCopy();
            renderedConfig.put("server_name", canonicalName);
            boolean admin = actor.hasGlobalRole(GlobalRole.ADMIN);
            Map<String, String> environment = new LinkedHashMap<>();
            if (transport == McpTransport.STDIO) {
                if (projectId != null) authorization.requireMcpSettingsEdit(actor);
                for (JsonNode entry : renderedConfig.path("environment")) {
                    bindSecret(environment, entry.path("name").asText(), entry.path("value"), server);
                }
            } else {
                JsonNode token = renderedConfig.at("/connection/auth/token");
                bindSecret(environment, McpEnvironmentNameUtil.bearerTokenName(token, canonicalName), token, server);
                for (JsonNode entry : renderedConfig.path("headers")) {
                    String header = entry.path("name").asText();
                    JsonNode value = entry.path("value");
                    bindSecret(environment, McpEnvironmentNameUtil.headerSecretName(value, canonicalName, header), value, server);
                }
                if (!admin && projectId != null) validateProjectEndpoint(renderedConfig);
            }
            if (!slots.tryAcquire()) return McpDiagnosticResult.failure("CONNECT", "MCP diagnostics are busy; try again shortly");
            try {
                var setting = new McpRunSnapshot.Setting(transport, renderedConfig, List.copyOf(environment.keySet()));
                var result = diagnostics.diagnose(canonicalName, setting, environment, admin, command.approveForThisCheck(), Duration.ofSeconds(20));
                // Vendor errors may echo agent environment or inherited credentials, just like diagnostic output.
                if (!admin && !result.success()) {
                    String reason = "CONNECT".equals(result.stage()) || "AGENT_STATUS".equals(result.stage())
                            ? "The agent could not confirm the MCP connection." : result.error();
                    return McpDiagnosticResult.failure(result.stage(), reason).withAgentResponse(result.agent(), null);
                }
                return result;
            } finally { slots.release(); }
        } catch (ValidationException e) {
            return McpDiagnosticResult.failure("CONFIGURATION", "Invalid MCP configuration: " + e.getMessage());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return McpDiagnosticResult.failure("CONFIGURATION", "Stored MCP configuration is invalid");
        }
    }

    private void bindSecret(Map<String, String> environment, String name, JsonNode value, McpServerSettingEntity server) {
        if (!"SECRET".equalsIgnoreCase(value.path("kind").asText().trim())) return;
        String text = value.path("value").asText("");
        if (text.isBlank()) {
            text = storedSecret(value, server)
                    .orElseThrow(() -> new ValidationException("MCP secret does not belong to this server or is unavailable"));
        }
        environment.put(name, text);
        ((ObjectNode) value).remove("value");
    }

    // Vendor-specific connection options and substitutions can run commands or read host files.
    private void validateProjectEndpoint(JsonNode config) {
        var connection = config.path("connection");
        var fields = connection.fieldNames();
        while (fields.hasNext()) {
            if (!PROJECT_HTTP_FIELDS.contains(fields.next())) {
                throw new ValidationException("Agent-specific connection options require administrator access");
            }
        }
        String url = connection.path("url").asText();
        if (!(url.startsWith("http://") || url.startsWith("https://"))) {
            throw new ValidationException("HTTP diagnostics require an HTTP or HTTPS URL");
        }
        String serialized = config.toString();
        if (AGENT_SUBSTITUTION.matcher(serialized).find()) {
            throw new ValidationException("Agent variable or file expansion requires administrator access");
        }
    }

    private Optional<String> storedSecret(JsonNode value, McpServerSettingEntity server) {
        UUID secretId;
        try { secretId = UUID.fromString(value.path("secret_id").asText()); }
        catch (IllegalArgumentException e) { return Optional.empty(); }
        return secrets.findById(secretId)
                .filter(s -> server != null && server.getId().equals(s.getServerId()))
                .map(s -> s.getSecretValue());
    }
}
