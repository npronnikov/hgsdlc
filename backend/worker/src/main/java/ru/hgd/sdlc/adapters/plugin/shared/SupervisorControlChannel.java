package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import jdk.net.ExtendedSocketOptions;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static java.nio.channels.SelectionKey.OP_ACCEPT;
import static java.nio.channels.SelectionKey.OP_READ;
import static java.nio.channels.SelectionKey.OP_WRITE;
import static java.nio.charset.StandardCharsets.UTF_8;

final class SupervisorControlChannel implements Closeable {
    private static final int VERSION = 1;
    private static final int MAX_FRAME = 4096;
    private static final long IO_TIMEOUT = Duration.ofSeconds(2).toNanos();
    private static final long POLL_MILLIS = 100;
    private static final long NO_DEADLINE = 0;
    private final SocketChannel socket;
    private final Process helper;
    private final String ticket;
    private final String nonce;
    private final ObjectReader reader;
    private final ObjectWriter writer;
    private final ByteBuffer input = ByteBuffer.allocate(MAX_FRAME);
    private final ByteBuffer frame = ByteBuffer.allocate(MAX_FRAME - 1);
    private long frameDeadline = NO_DEADLINE;

    private SupervisorControlChannel(SocketChannel socket, Process helper, String ticket, String nonce,
            ObjectMapper mapper) {
        this.socket = socket;
        this.helper = helper;
        this.ticket = ticket;
        this.nonce = nonce;
        this.reader = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        this.writer = mapper.writer().without(SerializationFeature.INDENT_OUTPUT);
        input.flip();
    }

    static SupervisorControlChannel accept(ServerSocketChannel listener, Process helper, String ticket, String nonce,
            UserPrincipal expectedPeer, ObjectMapper mapper, long deadline) throws IOException, InterruptedException {
        try (var selector = Selector.open()) {
            listener.register(selector, OP_ACCEPT);
            while (true) {
                requireTime(deadline, "Supervisor did not connect before its deadline");
                var socket = listener.accept();
                if (socket != null) {
                    try {
                        socket.configureBlocking(false);
                        if (!socket.supportedOptions().contains(ExtendedSocketOptions.SO_PEERCRED)
                                || !expectedPeer.equals(socket.getOption(ExtendedSocketOptions.SO_PEERCRED).user())) {
                            throw new IOException("Supervisor control peer UID did not match the worker");
                        }
                        return new SupervisorControlChannel(socket, helper, ticket, nonce, mapper);
                    } catch (IOException | RuntimeException failure) {
                        socket.close();
                        throw failure;
                    }
                }
                if (!helper.isAlive()) {
                    throw new EOFException("Supervisor exited before connecting");
                }
                poll(selector, deadline);
            }
        }
    }

    Frame receive(long deadline) throws IOException, InterruptedException {
        return receive(() -> deadline);
    }

    Frame receive(LongSupplier deadline) throws IOException, InterruptedException {
        try (var selector = Selector.open()) {
            socket.register(selector, OP_READ);
            while (true) {
                long readDeadline = earlierDeadline(deadline.getAsLong(), frameDeadline);
                requireTime(readDeadline, "Supervisor control read timed out");
                while (input.hasRemaining()) {
                    byte value = input.get();
                    if (value == '\n') {
                        frame.flip();
                        try {
                            requireTime(earlierDeadline(deadline.getAsLong(), frameDeadline), "Supervisor control read timed out");
                            return decode();
                        } finally {
                            frame.clear();
                            frameDeadline = NO_DEADLINE;
                        }
                    }
                    if (!frame.hasRemaining()) {
                        throw invalidFrame();
                    }
                    if (frame.position() == 0) {
                        frameDeadline = System.nanoTime() + IO_TIMEOUT;
                    }
                    frame.put(value);
                }
                // The helper can send its final frame and exit between an empty read and a liveness check.
                boolean helperExited = !helper.isAlive();
                input.clear();
                int count = socket.read(input);
                input.flip();
                if (count < 0 || count == 0 && helperExited) {
                    throw new EOFException("Supervisor ended without a complete control frame");
                }
                if (count == 0) {
                    poll(selector, earlierDeadline(deadline.getAsLong(), frameDeadline));
                }
            }
        }
    }

    private Frame decode() throws IOException {
        JsonNode node;
        try {
            node = reader.readTree(UTF_8.newDecoder().decode(frame).toString());
        } catch (IOException failure) {
            // Jackson and decoder errors can include the untrusted line and nonce.
            throw invalidFrame();
        }
        if (node == null || !node.isObject() || !exactInteger(node.get("v"), VERSION)
                || !textEquals(node.get("ticket"), ticket) || !textEquals(node.get("nonce"), nonce)) {
            throw invalidFrame();
        }
        String type = text(node.get("type"));
        return switch (type) {
            case "HELLO" -> new Frame(Kind.HELLO, pid(node.get("pid")), null, null);
            case "READY" -> new Frame(Kind.READY, 0, null, null);
            case "STARTED" -> new Frame(Kind.STARTED, pid(node.get("rootPid")), null, null);
            case "EXIT_CONFIRMED" -> parseConfirmation(node);
            case "ERROR" -> throw new IOException("Native supervisor reported an error");
            default -> throw invalidFrame();
        };
    }

    private Frame parseConfirmation(JsonNode node) throws IOException {
        if (!node.path("allChildrenReaped").isBoolean() || !node.path("allChildrenReaped").booleanValue()) {
            throw invalidFrame();
        }
        String reason = text(node.get("reason"));
        if ("NEVER_STARTED".equals(reason)) {
            if (!node.path("rootExit").isNull()) {
                throw invalidFrame();
            }
            return new Frame(Kind.EXIT_CONFIRMED, 0, ExitEvidence.neverStarted(), null);
        }
        var rootExit = RootExit.parse(node.get("rootExit"));
        if (switch (reason) {
            case "ROOT_EXITED" -> rootExit.kind() != RootExitKind.EXEC_ERROR;
            case "EXEC_FAILED" -> rootExit.kind() == RootExitKind.EXEC_ERROR;
            case "STOP_REQUESTED", "SIGNAL" -> true;
            default -> false;
        }) {
            return new Frame(Kind.EXIT_CONFIRMED, 0, ExitEvidence.treeReaped(), rootExit);
        }
        throw invalidFrame();
    }

    void send(String type, long deadline) throws IOException, InterruptedException {
        byte[] bytes = writer.writeValueAsBytes(Map.of("v", VERSION, "type", type, "ticket", ticket, "nonce", nonce));
        if (bytes.length >= MAX_FRAME) {
            throw invalidFrame();
        }
        ByteBuffer frame = ByteBuffer.allocate(bytes.length + 1).put(bytes).put((byte) '\n').flip();
        long writeDeadline = earlierDeadline(deadline, System.nanoTime() + IO_TIMEOUT);
        try (var selector = Selector.open()) {
            socket.register(selector, OP_WRITE);
            while (frame.hasRemaining()) {
                requireTime(writeDeadline, "Supervisor control write timed out");
                if (socket.write(frame) == 0) {
                    poll(selector, writeDeadline);
                }
            }
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }

    static long after(Duration timeout) {
        return System.nanoTime() + timeout.toNanos();
    }

    static long remaining(long deadline) {
        return Math.max(0L, deadline - System.nanoTime());
    }

    private static void poll(Selector selector, long deadline) throws IOException, InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        long wait = deadline == NO_DEADLINE ? POLL_MILLIS
                : Math.clamp(TimeUnit.NANOSECONDS.toMillis(remaining(deadline)), 1, POLL_MILLIS);
        selector.select(wait);
        selector.selectedKeys().clear();
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
    }

    private static long earlierDeadline(long first, long second) {
        return first == NO_DEADLINE || second != NO_DEADLINE && second - first < 0 ? second : first;
    }

    private static void requireTime(long deadline, String message) throws SocketTimeoutException {
        if (deadline != NO_DEADLINE && remaining(deadline) == 0) {
            throw new SocketTimeoutException(message);
        }
    }

    private static boolean exactInteger(JsonNode value, int expected) {
        return value != null && value.isIntegralNumber() && value.canConvertToInt() && value.intValue() == expected;
    }

    private static boolean textEquals(JsonNode value, String expected) {
        return value != null && value.isTextual() && value.textValue().equals(expected);
    }

    private static String text(JsonNode value) throws IOException {
        if (value == null || !value.isTextual()) {
            throw invalidFrame();
        }
        return value.textValue();
    }

    private static long pid(JsonNode value) throws IOException {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() <= 1) {
            throw invalidFrame();
        }
        return value.longValue();
    }

    private static IOException invalidFrame() {
        return new IOException("Invalid supervisor control frame");
    }

    enum Kind { HELLO, READY, STARTED, EXIT_CONFIRMED }

    record Frame(Kind kind, long pid, ExitEvidence evidence, RootExit rootExit) {}

    enum RootExitKind { EXIT_CODE, SIGNAL, EXEC_ERROR }

    record RootExit(RootExitKind kind, int value) {
        static RootExit parse(JsonNode node) throws IOException {
            if (node == null || !node.isObject() || node.size() != 2) {
                throw invalidFrame();
            }
            var value = node.get("value");
            if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
                throw invalidFrame();
            }
            int code = value.intValue();
            return switch (text(node.get("kind"))) {
                case "exitCode" -> checked(RootExitKind.EXIT_CODE, code, 0, 255);
                case "signal" -> checked(RootExitKind.SIGNAL, code, 1, 64);
                case "execError" -> checked(RootExitKind.EXEC_ERROR, code, 1, 4095);
                default -> throw invalidFrame();
            };
        }

        private static RootExit checked(RootExitKind kind, int value, int min, int max) throws IOException {
            if (value < min || value > max) {
                throw invalidFrame();
            }
            return new RootExit(kind, value);
        }
    }
}
