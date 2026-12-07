package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class McpDiagnosticShell {
    private McpDiagnosticShell() {}

    private static final Map<String, List<String>> DIAGNOSTIC_ENVIRONMENT = Map.of(
            "qwen", List.of("HOME", "QWEN_HOME", "QWEN_RUNTIME_DIR"),
            "gigacode", List.of("GIGACODE_HOME", "GIGACODE_RUNTIME_DIR", "QWEN_HOME", "QWEN_RUNTIME_DIR",
                    "QWEN_CODE_MCP_APPROVALS_PATH"),
            "opencode", List.of("XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME", "XDG_STATE_HOME",
                    "XDG_RUNTIME_DIR", "OPENCODE_CONFIG_DIR", "OPENCODE_CONFIG", "OPENCODE_CONFIG_CONTENT",
                    "OPENCODE_SERVER_USERNAME", "OPENCODE_SERVER_PASSWORD"));

    static ProcessBuilder prepare(String command, String agent, Path workspace,
                                  Map<String, String> environment, boolean login) {
        var builder = new ProcessBuilder().directory(workspace.toFile());
        UUID contextId = UUID.randomUUID();
        builder.environment().put("HGSDLC_ACP_RUN_ID", contextId.toString());
        builder.environment().put("HGSDLC_ACP_WORKSPACE_ROOT", workspace.toString());
        boolean codex = "codex".equals(agent);
        var overrides = environment == null ? Map.<String, String>of() : environment;
        overrides.forEach((key, value) -> {
            // Bash needs the operator's HOME to find the login profile. Qwen gets its isolated HOME afterwards.
            if (login && "qwen".equals(agent) && "HOME".equals(key)) return;
            if (!codex || !"CODEX_HOME".equals(key)) builder.environment().put(key, value);
        });
        var pinned = new LinkedHashMap<String, String>();
        for (String key : DIAGNOSTIC_ENVIRONMENT.getOrDefault(agent, List.of())) {
            if (overrides.containsKey(key)) pinned.put(key, overrides.get(key));
        }
        if (codex) pinned.put("CODEX_HOME", workspace.resolve(".codex-home").toString());
        String effectiveCommand = restoreAfterProfile(command, builder.environment(), pinned, contextId);
        builder.command(ProcessShells.bashCommand(effectiveCommand, login));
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
