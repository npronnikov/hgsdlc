package ru.hgd.sdlc.adapters.plugin.shared;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class SupervisorProtocolFixture {
    public static void main(String[] args) throws Exception {
        if (System.getenv("HGSDLC_ENV_CANARY") != null) System.exit(41);
        if (args[0].equals("self-check")) {
            return;
        }
        Files.writeString(Path.of("booted"), "helper");
        if (!args[2].equals(System.getenv("HGSDLC_PROCESS_LAUNCH_ID"))) {
            System.exit(2);
        }
        String scenario = System.getenv("HGSDLC_TEST_SUPERVISOR_SCENARIO");
        String nonce = System.getenv("HGSDLC_SUPERVISOR_NONCE");
        if (nonce == null || nonce.isEmpty()) System.exit(42);
        long pid = ProcessHandle.current().pid();
        try (var socket = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            socket.connect(UnixDomainSocketAddress.of(args[4]));
            var reader = new BufferedReader(new InputStreamReader(Channels.newInputStream(socket), UTF_8));
            var writer = new BufferedWriter(new OutputStreamWriter(Channels.newOutputStream(socket), UTF_8));
            String identity = "\"v\":2,\"ticket\":\"" + args[2] + "\",\"nonce\":\"" + nonce + "\"";
            if ("legacy".equals(scenario)) {
                frame(writer, identity.replace("\"v\":2", "\"v\":1"), "HELLO", ",\"pid\":" + pid);
                if (reader.readLine() != null) Files.writeString(Path.of("observed"), "unexpected command");
                return;
            }
            if ("wrong-identity".equals(scenario)) {
                frame(writer, identity.replace(nonce, "test-credential"), "HELLO", ",\"pid\":" + pid);
                if (reader.readLine() != null) {
                    Files.writeString(Path.of("observed"), "unexpected command");
                }
                return;
            }
            frame(writer, identity, "HELLO", ",\"pid\":" + pid);
            frame(writer, identity, "READY", "");

            String command = reader.readLine();
            if (command == null || !command.contains("\"type\"")) {
                System.exit(2);
            }
            if ("denied".equals(scenario)) {
                String observed = command.contains("\"STOP\"") ? "STOP" : "START";
                Files.writeString(Path.of("observed"), observed);
                frame(writer, identity, "EXIT_CONFIRMED",
                        ",\"reason\":\"NEVER_STARTED\",\"rootExit\":null,\"allChildrenReaped\":true");
                return;
            }
            boolean protectedLaunch = "landlock".equals(scenario);
            String profile = protectedLaunch ? "\"mode\":\"landlock\"" : "\"sandbox\":{\"mode\":\"off\"}";
            if (!command.contains(profile) || !command.contains("\"START\"")) {
                System.exit(2);
            }
            if ("lost-started".equals(scenario)) {
                frame(writer, identity, "READY", "");
                reader.readLine();
                return;
            }
            frame(writer, identity, "STARTED", ",\"rootPid\":" + (pid + 1));
            if (protectedLaunch) {
                frame(writer, identity, "EXIT_CONFIRMED",
                        ",\"reason\":\"SANDBOX_FAILED\",\"rootExit\":{\"kind\":\"sandboxError\","
                                + "\"stage\":\"restrict\",\"value\":1},\"allChildrenReaped\":true");
                return;
            }
            if ("missing-ack".equals(scenario)) {
                return;
            }
            if ("stop".equals(scenario) || "stop-delayed".equals(scenario)) {
                if (!reader.readLine().contains("\"STOP\"")) {
                    System.exit(2);
                }
                if ("stop-delayed".equals(scenario)) {
                    Thread.sleep(500);
                }
                frame(writer, identity, "EXIT_CONFIRMED",
                        ",\"reason\":\"STOP_REQUESTED\",\"rootExit\":{\"kind\":\"signal\",\"value\":15},"
                                + "\"allChildrenReaped\":true");
                return;
            }
            if ("exec-error".equals(scenario) || "exit-127".equals(scenario)) {
                String outcome = "exec-error".equals(scenario)
                        ? "\"reason\":\"EXEC_FAILED\",\"rootExit\":{\"kind\":\"execError\",\"value\":2}"
                        : "\"reason\":\"ROOT_EXITED\",\"rootExit\":{\"kind\":\"exitCode\",\"value\":127}";
                frame(writer, identity, "EXIT_CONFIRMED", "," + outcome + ",\"allChildrenReaped\":true");
                return;
            }
            if (!args[6].equals("payload") || !args[7].equals("argument with spaces")) {
                System.exit(2);
            }
            System.out.print("payload stdout");
            System.err.print("payload stderr");
            frame(writer, identity, "EXIT_CONFIRMED",
                    ",\"reason\":\"ROOT_EXITED\",\"rootExit\":{\"kind\":\"exitCode\",\"value\":37},"
                            + "\"allChildrenReaped\":true");
            if ("bad-exit".equals(scenario)) {
                System.exit(12);
            }
        }
    }

    private static void frame(BufferedWriter writer, String identity, String type, String extra) throws Exception {
        writer.write("{" + identity + ",\"type\":\"" + type + "\"" + extra + "}\n");
        writer.flush();
    }
}
