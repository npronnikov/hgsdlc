package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.log.AcpAgentLogParser;
import ru.hgd.sdlc.application.execution.log.AgentLogParser;
import ru.hgd.sdlc.application.execution.log.ClaudeAgentLogParser;
import ru.hgd.sdlc.application.execution.log.CodexAgentLogParser;
import ru.hgd.sdlc.application.execution.log.GigacodeAgentLogParser;
import ru.hgd.sdlc.application.execution.log.QwenAgentLogParser;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.EventFormat;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

@Service
public class NodeLogService {
    private static final Logger log = LoggerFactory.getLogger(NodeLogService.class);
    private static final int NODE_LOG_CHUNK_SIZE = 256 * 1024;

    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunWorkspacePaths runWorkspacePaths;
    private final ObjectMapper objectMapper;
    private final WorkspacePort workspacePort;
    private final AcpAgentLogParser acpAgentLogParser;
    private final List<AgentLogParser> agentLogParsers;
    private final AgentTemplateLoader agents;

    public NodeLogService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunWorkspacePaths runWorkspacePaths,
            ObjectMapper objectMapper,
            WorkspacePort workspacePort,
            AgentTemplateLoader agents
    ) {
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.runWorkspacePaths = runWorkspacePaths;
        this.objectMapper = objectMapper;
        this.workspacePort = workspacePort;
        this.acpAgentLogParser = new AcpAgentLogParser(objectMapper);
        this.agents = agents;
        this.agentLogParsers = List.of(
                acpAgentLogParser,
                new ClaudeAgentLogParser(objectMapper),
                new CodexAgentLogParser(objectMapper),
                new GigacodeAgentLogParser(objectMapper),
                new QwenAgentLogParser(objectMapper)
        );
    }

    // No service-level TX: the two entity loads get short repo TXs of their own, while the
    // body chunks a log file from disk — holding a pool connection for that I/O is the
    // exact anti-pattern the transaction audit flagged (M5).
    public NodeLogResult readNodeLog(UUID runId, UUID nodeExecutionId, long offset) {
        return readNodeLog(runId, nodeExecutionId, offset, NodeLogSource.STDOUT);
    }

    public NodeLogResult readNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source) {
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
        if (!workspacePort.exists(logPath)) {
            return new NodeLogResult("", offset, running);
        }
        if (ai && source == NodeLogSource.STDOUT) {
            return readAiNodeLog(run, logPath, offset, running);
        }
        return readRawNodeLog(logPath, offset, running);
    }

    private NodeLogResult readRawNodeLog(Path logPath, long offset, boolean running) {
        try {
            WorkspacePort.ReadChunkResult chunk = workspacePort.readChunk(logPath, offset, NODE_LOG_CHUNK_SIZE);
            if (chunk.normalizedOffset() >= chunk.fileLength()) {
                return new NodeLogResult("", chunk.fileLength(), running);
            }
            if (chunk.bytesRead() <= 0) {
                return new NodeLogResult("", chunk.normalizedOffset(), running);
            }
            String content = new String(chunk.data(), 0, chunk.bytesRead(), StandardCharsets.UTF_8);
            return new NodeLogResult(content, chunk.normalizedOffset() + chunk.bytesRead(), running);
        } catch (IOException ex) {
            log.warn("Failed to read node log at {}: {}", logPath, ex.getMessage());
            return new NodeLogResult("", offset, running);
        }
    }

    private NodeLogResult readAiNodeLog(RunEntity run, Path logPath, long offset, boolean running) {
        try {
            WorkspacePort.ReadChunkResult chunk = workspacePort.readChunk(logPath, offset, NODE_LOG_CHUNK_SIZE);
            if (chunk.normalizedOffset() >= chunk.fileLength()) {
                return new NodeLogResult("", chunk.fileLength(), running);
            }
            if (chunk.bytesRead() <= 0) {
                return new NodeLogResult("", chunk.normalizedOffset(), running);
            }
            int consumedBytes = consumedLineDelimitedBytes(
                    chunk.data(),
                    chunk.bytesRead(),
                    chunk.normalizedOffset() + chunk.bytesRead() >= chunk.fileLength()
            );
            if (consumedBytes <= 0) {
                return new NodeLogResult("", chunk.normalizedOffset(), running);
            }
            String rawChunk = new String(chunk.data(), 0, consumedBytes, StandardCharsets.UTF_8);
            AgentLogParser parser = acpAgentLogParser.looksLikeAcp(rawChunk)
                    ? acpAgentLogParser
                    : resolveParser(resolveCodingAgent(run));
            String content = parser.parseChunk(rawChunk);
            return new NodeLogResult(content, chunk.normalizedOffset() + consumedBytes, running);
        } catch (IOException ex) {
            log.warn("Failed to read AI node log at {}: {}", logPath, ex.getMessage());
            return new NodeLogResult("", offset, running);
        }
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
            return agents.defaultCodingAgent();
        }
        try {
            JsonNode root = objectMapper.readTree(flowSnapshotJson);
            return root.path("coding_agent").asText(agents.defaultCodingAgent());
        } catch (JsonProcessingException ex) {
            return agents.defaultCodingAgent();
        }
    }

    private AgentLogParser resolveParser(String codingAgent) {
        var format = agents.isSupported(codingAgent) ? agents.descriptor(codingAgent).getLogFormat()
                : EventFormat.PLAIN;
        return agentLogParsers.stream()
                .filter(parser -> parser.format() == format)
                .findFirst()
                .orElse(raw -> raw);
    }

    private RunEntity getRunEntity(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }
}
