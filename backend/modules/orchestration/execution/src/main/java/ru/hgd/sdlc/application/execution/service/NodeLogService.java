package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.log.AgentLogParser;
import ru.hgd.sdlc.application.execution.log.AcpAgentLogParser;
import ru.hgd.sdlc.application.execution.log.ClaudeAgentLogParser;
import ru.hgd.sdlc.application.execution.log.CodexAgentLogParser;
import ru.hgd.sdlc.application.execution.log.GigacodeAgentLogParser;
import ru.hgd.sdlc.application.execution.log.QwenAgentLogParser;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.LocalNodeLogReader;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

@Service
public class NodeLogService implements LocalNodeLogReader {
    private static final Logger log = LoggerFactory.getLogger(NodeLogService.class);
    private static final int NODE_LOG_CHUNK_SIZE = 256 * 1024;

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunWorkspacePaths runWorkspacePaths;
    private final ObjectMapper objectMapper;
    private final WorkspacePort workspacePort;
    private final AcpAgentLogParser acpAgentLogParser;
    private final List<AgentLogParser> agentLogParsers;
    private final AgentLogParser qwenAgentLogParser;

    public NodeLogService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunWorkspacePaths runWorkspacePaths,
            ObjectMapper objectMapper,
            WorkspacePort workspacePort
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.runWorkspacePaths = runWorkspacePaths;
        this.objectMapper = objectMapper;
        this.workspacePort = workspacePort;
        this.acpAgentLogParser = new AcpAgentLogParser(objectMapper);
        this.qwenAgentLogParser = new QwenAgentLogParser(objectMapper);
        this.agentLogParsers = List.of(
                new ClaudeAgentLogParser(objectMapper),
                new CodexAgentLogParser(objectMapper),
                new GigacodeAgentLogParser(objectMapper),
                qwenAgentLogParser
        );
    }

    // No service-level TX: the two entity loads get short repo TXs of their own, while the
    // body chunks a log file from disk — holding a pool connection for that I/O is the
    // exact anti-pattern the transaction audit flagged (M5).
    public NodeLogResult readNodeLog(UUID runId, UUID nodeExecutionId, long offset) {
        return readNodeLog(runId, nodeExecutionId, offset, NodeLogSource.STDOUT);
    }

    @Override
    public NodeLogResult readNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source) {
        var target = resolveLog(runId, nodeExecutionId, source);
        Path logPath = target.path();
        boolean running = target.running();
        if (!workspacePort.exists(logPath)) {
            return new NodeLogResult("", offset, running);
        }
        try {
            if (target.ai()) {
                return readAiNodeLog(target.run(), logPath, offset, running, Long.MAX_VALUE, new AgentLogParser.Context());
            }
            return readRawNodeLog(logPath, offset, running, Long.MAX_VALUE);
        } catch (IOException ex) {
            log.warn("Failed to read node log at {}: {}", logPath, ex.getMessage());
            return new NodeLogResult("", offset, running);
        }
    }

    private record LogTarget(RunEntity run, Path path, boolean ai, boolean running) {}

    private LogTarget resolveLog(UUID runId, UUID nodeExecutionId, NodeLogSource source) {
        RunEntity run = getRunEntity(runId);
        NodeExecutionEntity execution = nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + nodeExecutionId));
        Path nodeDir = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve("nodes")
                .resolve(execution.getNodeId())
                .resolve("attempt-" + execution.getAttemptNo());
        boolean ai = NodeKind.AI.equals(execution.getNodeKind());
        String logFileName = source == NodeLogSource.STDERR
                ? (ai ? "agent.stderr.log" : "command.stderr.log")
                : (ai ? "agent.stdout.log" : "command.stdout.log");
        Path logPath = nodeDir.resolve(logFileName);
        boolean running = execution.getStatus() == NodeExecutionStatus.RUNNING
                || execution.getStatus() == NodeExecutionStatus.CREATED;
        return new LogTarget(run, logPath, ai && source == NodeLogSource.STDOUT, running);
    }

    @Override
    public Window openWindow(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source) throws IOException {
        var target = resolveLog(runId, nodeExecutionId, source);
        Path path = target.path();
        var file = workspacePort.inspectLogFile(path);
        long size = file.map(WorkspacePort.LogFileInfo::size).orElse(0L);
        String fileId = file.map(WorkspacePort.LogFileInfo::fileId).orElse(null);
        boolean hasStderr = source == NodeLogSource.STDERR ? size > 0 : hasErrorOutput(path);
        long start = offset > size ? 0 : Math.max(0, offset);
        boolean oversizedEvent = false;
        // A previous poll may have skipped an oversized event before its newline arrived.
        // Never render the continuation as a standalone plain-text AI message.
        boolean insideEvent = false;
        if (target.ai() && start > WINDOW_BYTES && start < size && size - start <= WINDOW_BYTES) {
            var previous = workspacePort.readChunk(path, start - 1, 1);
            insideEvent = previous.bytesRead() == 1 && previous.data()[0] != '\n';
        }
        if (insideEvent || size - start > WINDOW_BYTES) {
            start = tailStart(path, size, target.ai());
            oversizedEvent = target.ai() && skippedLargeEvent(path, start);
        }
        var context = target.ai() ? new AgentLogParser.Context() : null;
        return new Window(start, size, target.running(), oversizedEvent, fileId, hasStderr, position -> {
            var block = target.ai()
                    ? readAiNodeLog(target.run(), path, position, target.running(), size, context)
                    : readRawNodeLog(path, position, target.running(), size);
            // readChunk opens a fresh descriptor. A rotation between blocks must
            // end this response before bytes from the replacement reach the UI.
            var current = workspacePort.inspectLogFile(path);
            if (current.isEmpty() || !current.get().fileId().equals(fileId) || current.get().size() < size) {
                throw new IOException("Log changed while reading");
            }
            return block;
        });
    }

    private boolean hasErrorOutput(Path stdout) {
        Path stderr = stdout.resolveSibling(stdout.getFileName().toString().replace(".stdout.", ".stderr."));
        try {
            return workspacePort.inspectLogFile(stderr).map(info -> info.size() > 0).orElse(false);
        } catch (IOException unreadable) {
            // Keep the switch available so selecting stderr surfaces its own read error.
            return true;
        }
    }

    // A cut inside an ordinary record only needs the usual tail notice. Check the
    // preceding delimiter in bounded blocks, without passing a partial event to a parser.
    private boolean skippedLargeEvent(Path path, long start) throws IOException {
        long lower = start - WINDOW_BYTES - 1;
        if (lower < 0) {
            return false;
        }
        long end = start - 1;
        while (end > lower) {
            long position = Math.max(lower, end - NODE_LOG_CHUNK_SIZE);
            var chunk = workspacePort.readChunk(path, position, (int) (end - position));
            for (int i = chunk.bytesRead() - 1; i >= 0; i--) {
                if (chunk.data()[i] == '\n') {
                    return false;
                }
            }
            end = position;
        }
        return true;
    }

    private long tailStart(Path path, long size, boolean ai) throws IOException {
        long boundary = size - WINDOW_BYTES;
        // Look back one byte to retain the first record when the cut is exactly on a line boundary.
        var chunk = workspacePort.readChunk(path, boundary - 1, ai ? WINDOW_BYTES + 1 : NODE_LOG_CHUNK_SIZE);
        for (int i = 0; i < chunk.bytesRead(); i++) {
            if (chunk.data()[i] == '\n') {
                return boundary + i;
            }
        }
        // Never feed an AI parser the middle of a record. Plain output can be one long line.
        if (ai) {
            return size;
        }
        int index = 1;
        while (index < chunk.bytesRead() && (chunk.data()[index] & 0xc0) == 0x80) {
            index++;
        }
        return boundary + index - 1;
    }

    private NodeLogResult readRawNodeLog(Path logPath, long offset, boolean running, long end) throws IOException {
        WorkspacePort.ReadChunkResult chunk = workspacePort.readChunk(logPath, offset, (int) Math.min(NODE_LOG_CHUNK_SIZE, end - offset));
        if (chunk.normalizedOffset() >= chunk.fileLength()) {
            return new NodeLogResult("", chunk.fileLength(), running);
        }
        if (chunk.bytesRead() <= 0) {
            return new NodeLogResult("", chunk.normalizedOffset(), running);
        }
        int length = chunk.bytesRead();
        if (running || chunk.normalizedOffset() + length < chunk.fileLength()) {
            length = completeUtf8Bytes(chunk.data(), length);
        }
        String content = new String(chunk.data(), 0, length, StandardCharsets.UTF_8);
        return new NodeLogResult(content, chunk.normalizedOffset() + length, running);
    }

    // Leave an incomplete trailing character at its original byte offset for the next read.
    private static int completeUtf8Bytes(byte[] data, int length) {
        int start = length - 1;
        while (start > 0 && (data[start] & 0xc0) == 0x80) {
            start--;
        }
        int lead = data[start] & 0xff;
        if (lead < 0xc2 || lead > 0xf4) {
            return length;
        }
        int width = lead < 0xe0 ? 2 : lead < 0xf0 ? 3 : 4;
        return length - start < width ? start : length;
    }

    private NodeLogResult readAiNodeLog(RunEntity run, Path logPath, long offset, boolean running, long end,
                                         AgentLogParser.Context context) throws IOException {
        WorkspacePort.ReadChunkResult chunk = workspacePort.readChunk(logPath, offset, (int) Math.min(NODE_LOG_CHUNK_SIZE, end - offset));
        if (chunk.normalizedOffset() >= chunk.fileLength()) {
            return new NodeLogResult("", chunk.fileLength(), running);
        }
        if (chunk.bytesRead() <= 0) {
            return new NodeLogResult("", chunk.normalizedOffset(), running);
        }
        // A live AI writer can stop in the middle of an event. Keep its original
        // byte cursor until the newline arrives or a terminal snapshot confirms EOF.
        boolean acceptTail = end == Long.MAX_VALUE || !running;
        int consumedBytes = consumedLineDelimitedBytes(
                chunk.data(),
                chunk.bytesRead(),
                acceptTail && chunk.normalizedOffset() + chunk.bytesRead() >= chunk.fileLength()
        );
        if (consumedBytes <= 0 && end != Long.MAX_VALUE && chunk.bytesRead() == NODE_LOG_CHUNK_SIZE) {
            // A single event may exceed the normal block size.
            chunk = workspacePort.readChunk(logPath, offset, (int) (end - offset));
            consumedBytes = consumedLineDelimitedBytes(chunk.data(), chunk.bytesRead(),
                    acceptTail && chunk.normalizedOffset() + chunk.bytesRead() >= chunk.fileLength());
        }
        if (consumedBytes <= 0) {
            return new NodeLogResult("", chunk.normalizedOffset(), running);
        }
        String rawChunk = new String(chunk.data(), 0, consumedBytes, StandardCharsets.UTF_8);
        AgentLogParser parser = acpAgentLogParser.looksLikeAcp(rawChunk)
                ? acpAgentLogParser
                : resolveParser(resolveCodingAgent(run));
        String content = parser.parseChunk(rawChunk, context);
        return new NodeLogResult(content, chunk.normalizedOffset() + consumedBytes, running);
    }

    private int consumedLineDelimitedBytes(byte[] buffer, int readBytes, boolean eof) {
        for (int i = readBytes - 1; i >= 0; i--) {
            if (buffer[i] == '\n') {
                return i + 1;
            }
        }
        return eof ? readBytes : 0;
    }

    private String resolveCodingAgent(RunEntity run) {
        String flowSnapshotJson = run.getFlowSnapshotJson();
        if (flowSnapshotJson == null || flowSnapshotJson.isBlank()) {
            return "qwen";
        }
        try {
            JsonNode root = objectMapper.readTree(flowSnapshotJson);
            return root.path("coding_agent").asText("qwen");
        } catch (JsonProcessingException ex) {
            return "qwen";
        }
    }

    private AgentLogParser resolveParser(String codingAgent) {
        return agentLogParsers.stream()
                .filter(parser -> parser.supports(codingAgent))
                .findFirst()
                .orElse(qwenAgentLogParser);
    }

    private RunEntity getRunEntity(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }
}
