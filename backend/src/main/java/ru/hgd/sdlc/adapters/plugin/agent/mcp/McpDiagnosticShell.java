package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

final class McpDiagnosticShell {
    private McpDiagnosticShell() {}

    private static final Map<String, List<String>> DIAGNOSTIC_ENVIRONMENT = Map.of(
            "qwen", List.of("HOME", "QWEN_HOME", "QWEN_RUNTIME_DIR"),
            "gigacode", List.of("GIGACODE_HOME", "GIGACODE_RUNTIME_DIR", "QWEN_HOME", "QWEN_RUNTIME_DIR",
                    "QWEN_CODE_MCP_APPROVALS_PATH"),
            "opencode", List.of("XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME", "XDG_STATE_HOME",
                    "XDG_RUNTIME_DIR", "OPENCODE_CONFIG_DIR", "OPENCODE_CONFIG", "OPENCODE_CONFIG_CONTENT",
                    "OPENCODE_SERVER_USERNAME", "OPENCODE_SERVER_PASSWORD"));

    private static final List<String> SETTINGS_PATH_KEYS = List.of("HOME", "QWEN_HOME", "GIGACODE_HOME",
            "QWEN_CODE_MCP_APPROVALS_PATH");

    static Map<String, String> settingsPathEnvironment(AgentMcpProbe.Request request)
            throws IOException, InterruptedException, TimeoutException {
        var paths = new HashMap<String, String>();
        if (!request.loginShell()) {
            for (String key : SETTINGS_PATH_KEYS) {
                String value = request.environment().getOrDefault(key, System.getenv(key));
                if (value != null) paths.put(key, value);
            }
            return paths;
        }

        // A profile may write to stdout. Only read the selected paths from our private result file.
        Path result = Files.createTempFile(request.workspace(), ".profile-paths-", ".tmp");
        try {
            String script = """
                    exec > "$1" || exit 1
                    shift
                    for key do
                        value=
                        # Match this exact name among exported variables, preserving its value verbatim.
                        if compgen -A export -X "!$key" > /dev/null; then value=${!key-}; fi
                        if [[ -n "$value" && "$OSTYPE" == msys* ]]; then
                            value=$(cygpath -am -- "$value") || exit 1
                        elif [[ -n "$value" && "$value" != /* ]]; then
                            value="$PWD/$value"
                        fi
                        printf '%s\\0' "$value"
                    done
                    """;
            var command = new ArrayList<>(ProcessShells.bashCommand(script, true));
            command.add("mcp-profile-paths");
            command.add(result.toAbsolutePath().toString());
            command.addAll(SETTINGS_PATH_KEYS);
            var builder = shellBuilder(request.agent(), request.workspace(), request.environment(), true, request.contextId())
                    .command(command).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
            request.runProfileLookup(builder);
            String[] values = Files.readString(result).split("\0", -1);
            if (values.length != SETTINGS_PATH_KEYS.size() + 1) {
                throw new IOException("Could not resolve agent settings paths from the login shell");
            }
            for (int i = 0; i < SETTINGS_PATH_KEYS.size(); i++) {
                if (!values[i].isEmpty()) paths.put(SETTINGS_PATH_KEYS.get(i), values[i]);
            }
            return paths;
        } finally {
            Files.deleteIfExists(result);
        }
    }

    static ProcessBuilder prepare(String command, String agent, Path workspace,
                                  Map<String, String> environment, boolean login, UUID contextId) {
        var overrides = environment == null ? Map.<String, String>of() : environment;
        var builder = shellBuilder(agent, workspace, overrides, login, contextId);
        var pinned = new LinkedHashMap<String, String>();
        for (String key : DIAGNOSTIC_ENVIRONMENT.getOrDefault(agent, List.of())) {
            if (overrides.containsKey(key)) pinned.put(key, overrides.get(key));
        }
        if ("codex".equals(agent)) pinned.put("CODEX_HOME", workspace.resolve(".codex-home").toString());
        String effectiveCommand = restoreAfterProfile(command, builder.environment(), pinned, contextId);
        builder.command(ProcessShells.bashCommand(effectiveCommand, login));
        return builder;
    }

    private static ProcessBuilder shellBuilder(String agent, Path workspace, Map<String, String> overrides,
                                               boolean login, UUID contextId) {
        var builder = new ProcessBuilder().directory(workspace.toFile());
        overrides.forEach((key, value) -> {
            // Keep the operator's home until the profile has run.
            if (login && "qwen".equals(agent) && "HOME".equals(key)) return;
            if ("codex".equals(agent) && "CODEX_HOME".equals(key)) return;
            builder.environment().put(key, value);
        });
        builder.environment().put("HGSDLC_ACP_RUN_ID", contextId.toString());
        builder.environment().put("HGSDLC_ACP_WORKSPACE_ROOT", workspace.toString());
        return builder;
    }

    // Bash sources the operator profile before -c. Carry platform-owned values across that boundary in the
    // environment, including secrets and multiline JSON. Only variable names may enter argv or shell traces.
    private static String restoreAfterProfile(String command, Map<String, String> environment, Map<String, String> pinned,
                                       UUID contextId) {
        if (pinned.isEmpty()) return command;
        String prefix = "_hgsdlc_" + contextId.toString().replace("-", "");
        var script = new StringBuilder(prefix).append("() { local -; set +x;\n");
        pinned.forEach((key, value) -> {
            String alias = prefix + "_" + key;
            environment.put(alias, value);
            if ("CODEX_HOME".equals(key)) {
                script.append("local target=\"$").append(alias).append("\"\n").append(COPY_CODEX_PROFILE_AUTH);
            }
            script.append("export ").append(key).append("=\"${").append(alias)
                    .append("?}\" || return 1\nunset ").append(alias).append("\n");
        });
        return script.append("}\n").append(prefix).append(" || exit 1\nunset -f ").append(prefix)
                .append("\n").append(command).toString();
    }

    // Keep an existing workspace login. Publish a new auth file only after the copy is complete.
    private static final String COPY_CODEX_PROFILE_AUTH = """
            local source="${CODEX_HOME:-$HOME/.codex}/auth.json"
            if [[ -f "$source" && ! -e "$target/auth.json" ]]; then
              (
                umask 077
                [[ ! -L "$target" && ! -L "$target/auth.json" ]] && mkdir -p -- "$target" || exit 1
                tmp=$(mktemp "$target/.auth.XXXXXXXX") || exit 1
                trap 'rm -f -- "$tmp"' EXIT
                cat -- "$source" > "$tmp" && mv -n -- "$tmp" "$target/auth.json"
              ) || return 1
            fi
            """;
}
