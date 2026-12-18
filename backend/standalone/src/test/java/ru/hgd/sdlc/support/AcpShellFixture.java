package ru.hgd.sdlc.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** A local ACP peer with bounded reads; no downloads, credentials or model calls. */
public final class AcpShellFixture {
    private AcpShellFixture() {
    }

    public static String command(Path directory, String mode) throws IOException {
        return command(directory, mode, "fixture-model");
    }

    public static String command(Path directory, String mode, String model) throws IOException {
        if (!model.matches("[a-zA-Z0-9._/-]+")) {
            throw new IllegalArgumentException("Invalid fixture model ID");
        }
        Files.createDirectories(directory);
        Path script = directory.resolve("agent.sh");
        Files.writeString(script, """
                printf '%%s\\n' "$BASH" > %s
                printf '%%s\\n' "$HGSDLC_ACP_RUN_ID" "$HGSDLC_ACP_WORKSPACE_ROOT" > %s
                pid=$$
                if [[ "$OSTYPE" == msys* || "$OSTYPE" == cygwin* ]]; then
                    [[ -r /proc/$$/winpid ]] || exit 1
                    read -r pid < /proc/$$/winpid
                fi
                printf '%%s\\n' "$pid" > %s
                printf '%%s\\n' fixture-started >&2
                while IFS= read -r -t 10 request; do
                    printf '%%s\\n' "$request" >> %s
                    if [[ "$request" == *'"method":"initialize"'* ]]; then
                        case %s in
                            initialize-error) printf '%%s\\n' '{"jsonrpc":"2.0","id":1,"error":{"code":-32603,"message":"fixture initialize failure"}}' ;;
                            initialize-slow)
                                sleep 6
                                printf '%%s\\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1}}'
                                ;;
                            initialize-held)
                                release=%s
                                for ((i=0; i<150; i++)); do
                                    [[ -e "$release" ]] && break
                                    sleep 0.1
                                done
                                [[ -e "$release" ]] || exit 1
                                printf '%%s\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1}}'
                                ;;
                            initialize-then-exit)
                                printf '%%s\\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1}}'
                                sleep 1
                                exit 0
                                ;;
                            opencode|opencode-lost-new) printf '%%s\\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1,"agentInfo":{"name":"OpenCode"},"agentCapabilities":{"sessionCapabilities":{"list":{},"delete":{}}}}}' ;;
                            silent) : ;;
                            *) printf '%%s\\n' '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1}}' ;;
                        esac
                    elif [[ "$request" == *'"method":"session/new"'* ]]; then
                        case %s in
                            session-error) printf '%%s\\n' '{"jsonrpc":"2.0","id":2,"error":{"code":-32603,"message":"fixture session failure"}}' ;;
                            session-silent) : ;;
                            opencode-lost-new) exit 0 ;;
                            *) printf '%%s\\n' '{"jsonrpc":"2.0","id":2,"result":{"sessionId":"fixture-session","models":{"availableModels":[{"modelId":"fixture-model","name":"Fixture","description":"local peer"}],"currentModelId":"fixture-model"}}}' ;;
                        esac
                    elif [[ %s == prompt-ok ]]; then
                        id_pattern='"id":([0-9]+)'
                        if [[ "$request" =~ $id_pattern ]]; then
                            id="${BASH_REMATCH[1]}"
                            case "$request" in
                                *'"method":"session/load"'*)
                                    printf '{"jsonrpc":"2.0","id":%%s,"result":{"sessionId":"fixture-session","models":{"availableModels":[{"modelId":"fixture-model","name":"Fixture","description":"local peer"}],"currentModelId":"fixture-model"}}}\n' "$id" ;;
                                *'"method":"qwen/status/session/tasks"'*)
                                    printf '{"jsonrpc":"2.0","id":%%s,"result":{"v":1,"sessionId":"fixture-session","tasks":[]}}\n' "$id" ;;
                                *'"method":"session/prompt"'*)
                                    printf '{"jsonrpc":"2.0","id":%%s,"result":{"stopReason":"end_turn"}}\n' "$id" ;;
                            esac
                        fi
                    fi
                done
                """.formatted(
                quote(directory.resolve("bash.txt")), quote(directory.resolve("environment.txt")),
                quote(directory.resolve("pid.txt")), quote(directory.resolve("requests.jsonl")),
                quote(mode), quote(directory.resolve("release-initialize")), quote(mode), quote(mode))
                .replace("fixture-model", model));
        return ". " + quote(script);
    }

    public static void assertStopped(Path directory) throws Exception {
        long pid = Long.parseLong(Files.readString(directory.resolve("pid.txt")).strip());
        var process = ProcessHandle.of(pid);
        if (process.isPresent()) {
            process.get().onExit().get(3, TimeUnit.SECONDS);
        }
    }

    public static void cleanup(Path directory) throws Exception {
        Path pidFile = directory.resolve("pid.txt");
        if (Files.exists(pidFile)) {
            ProcessHandle.of(Long.parseLong(Files.readString(pidFile).strip())).ifPresent(process -> {
                if (process.isAlive()) {
                    process.destroyForcibly();
                }
            });
            assertStopped(directory);
        }
    }

    private static String quote(Path path) {
        return quote(path.toAbsolutePath().toString().replace('\\', '/'));
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
