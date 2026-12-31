package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogChunk;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogReader;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceHealth;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceReader;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.event.WorkspaceCleanupQueued;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerQueries;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerWorkspaceReader;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerWorkspaceWriter;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerGateContext;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerLifecycle;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerTakeover;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerWakeSender;
import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.RunCodeChangesResult;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.RunFileDiffResult;
import ru.hgd.sdlc.application.execution.result.RunRawFileResult;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.User;

import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

public class WorkerHttpClient implements RunOwnerWorkspaceReader, RunOwnerWorkspaceWriter, RunOwnerGateContext,
        RunOwnerLifecycle, RunOwnerTakeover, BenchmarkSourceReader, BenchmarkJudgeLogReader, WorkerWakeSender {
    private static final Logger log = LoggerFactory.getLogger(WorkerHttpClient.class);
    private static final Duration LOG_HEADER_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration LOG_IDLE_TIMEOUT = Duration.ofSeconds(25);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration WAKE_TIMEOUT = Duration.ofSeconds(2);

    private final RunOwnerQueries queue;
    private final WorkerRouteDirectory routes;
    private final ObjectMapper mapper;
    private final WorkerOwnerReadProof ownerProof;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public WorkerHttpClient(RunOwnerQueries queue, WorkerRouteDirectory routes, ObjectMapper mapper) {
        this(queue, routes, mapper, null);
    }

    public WorkerHttpClient(RunOwnerQueries queue, WorkerRouteDirectory routes, ObjectMapper mapper,
                            WorkerOwnerReadProof ownerProof) {
        this.ownerProof = ownerProof;
        this.queue = queue;
        this.routes = routes;
        this.mapper = mapper;
    }

    @Override
    public Outcome send(Route destination, UUID runId) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof User) || !isHttpEndpoint(destination.endpoint())) {
            return Outcome.UNAVAILABLE;
        }
        String authorization = requestAuthorization();
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return Outcome.UNAVAILABLE;
        }
        var identity = destination.identity();
        String path = WorkerWakeRequest.PATH.replace("{runId}", runId.toString());
        return sendWake(destination, path, authorization, new WorkerWakeRequest(identity.workerId(), identity.incarnationId()));
    }

    @TransactionalEventListener
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void wakeWorkspaceCleanupAfterCommit(WorkspaceCleanupQueued event) {
        String authorization = requestAuthorization();
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return;
        }
        for (String workerId : event.workerIds()) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            try {
                wakeWorkspaceCleanup(workerId, authorization);
            } catch (RuntimeException failure) {
                log.warn("Workspace cleanup wake deferred for worker {} ({})", workerId, failure.getClass().getSimpleName());
            }
        }
    }

    private void wakeWorkspaceCleanup(String workerId, String authorization) {
        var destination = routes.lookup(workerId).filter(route -> route.state() == State.READY || route.state() == State.DRAINING)
                .filter(route -> isHttpEndpoint(route.endpoint())).orElse(null);
        if (destination == null) {
            return;
        }
        var identity = destination.identity();
        var outcome = sendWake(destination, WorkerWorkspaceCleanupWakeRequest.PATH, authorization,
                new WorkerWorkspaceCleanupWakeRequest(workerId, identity.incarnationId()));
        if (outcome == Outcome.STALE_INCARNATION) {
            routes.refreshAfterMismatch(identity);
        } else if (outcome == Outcome.UNAVAILABLE) {
            routes.refreshAfterFailure(destination);
        }
    }

    private Outcome sendWake(Route destination, String path, String authorization, Object payload) {
        try {
            var request = post(destination.endpoint().resolve(path), authorization, WAKE_TIMEOUT, payload).build();
            return switch (http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()) {
                case 202 -> Outcome.DELIVERED;
                case 409 -> Outcome.STALE_INCARNATION;
                default -> Outcome.UNAVAILABLE;
            };
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Outcome.UNAVAILABLE;
        } catch (IOException failure) {
            return Outcome.UNAVAILABLE;
        }
    }

    @Override
    public RunCodeTreeResult readTree(UUID runId, String path, String authorization) {
        return exchange(runId, "tree", authorization, RunCodeTreeResult.class, identity -> new WorkerRunWorkspaceRequest(identity, path));
    }

    @Override
    public RunCodeChangesResult readChanges(UUID runId, String authorization) {
        return exchange(runId, "changes", authorization, RunCodeChangesResult.class, identity -> new WorkerRunWorkspaceRequest(identity, null));
    }

    @Override
    public GateChangesResult readGateChanges(UUID runId, UUID gateId, String authorization) {
        return exchange(runId, "gate-changes", authorization, GateChangesResult.class,
                identity -> WorkerRunWorkspaceRequest.forGate(identity, gateId, null, null));
    }

    @Override
    public GateDiffResult readGateDiff(UUID runId, UUID gateId, String path, String reviewHeadSha, String authorization) {
        return exchange(runId, "gate-diff", authorization, GateDiffResult.class,
                identity -> WorkerRunWorkspaceRequest.forGate(identity, gateId, path, reviewHeadSha));
    }

    @Override
    public RunFileDiffResult readDiff(UUID runId, String path, String authorization) {
        return exchange(runId, "diff", authorization, RunFileDiffResult.class, identity -> new WorkerRunWorkspaceRequest(identity, path));
    }

    @Override
    public RunFileContentResult readFile(UUID runId, String path, String authorization) {
        return exchange(runId, "file", authorization, RunFileContentResult.class, identity -> new WorkerRunWorkspaceRequest(identity, path));
    }

    @Override
    public RunRawFileResult readRawFile(UUID runId, String path, String authorization) {
        return exchange(runId, "file-raw", authorization, RunRawFileResult.class, identity -> new WorkerRunWorkspaceRequest(identity, path));
    }

    @Override
    public List<RunPrStateView> readPrStates(UUID runId, String authorization) {
        return List.of(exchange(runId, "pr-states", authorization, RunPrStateView[].class,
                identity -> new WorkerRunWorkspaceRequest(identity, null)));
    }

    @Override
    public ArtifactDownload openArtifactDownload(UUID runId, UUID gateId, UUID artifactVersionId,
                                                 long expectedGateVersion, String authorization) {
        String path = WorkerRunWorkspaceRequest.PATH.replace("{runId}", runId.toString())
                + WorkerRunWorkspaceRequest.Download.OPERATION;
        for (int attempt = 0; attempt < 2; attempt++) {
            var destination = requireOwner(runId);
            try {
                var payload = new WorkerRunWorkspaceRequest.Download(destination.identity(), gateId,
                        artifactVersionId, expectedGateVersion);
                var request = downloadRequest(destination, path, payload, authorization);
                var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
                var stream = new WorkerLogBody(response.body(), LOG_IDLE_TIMEOUT);
                boolean accepted = false;
                try {
                    if (response.statusCode() == 503 && WorkerHttpRouteStatus.refreshIfRejected(response, destination, routes)) {
                        continue;
                    }
                    if (response.statusCode() != 200) {
                        throw downloadError(response);
                    }
                    var result = verifiedDownload(response, stream);
                    accepted = true;
                    return result;
                } finally {
                    if (!accepted) {
                        stream.close();
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw unavailable();
            } catch (IOException failure) {
                routes.refreshAfterFailure(destination);
                throw unavailable();
            }
        }
        throw unavailable();
    }

    private HttpRequest downloadRequest(Route destination, String path, WorkerRunWorkspaceRequest.Download payload,
                                        String authorization) throws JsonProcessingException {
        var principal = ownerPrincipal(authorization, null);
        if (principal != null) {
            return signedRead(destination, path, principal, payload);
        }
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw new AuthException("A user credential is required for worker I/O");
        }
        return post(destination.endpoint().resolve(path), authorization, REQUEST_TIMEOUT, payload).build();
    }

    private RuntimeException downloadError(HttpResponse<?> response) {
        int status = response.statusCode();
        String code = response.headers().firstValue(WorkerRunWorkspaceRequest.Download.ERROR).orElse("");
        for (ArtifactDownload.Reason reason : ArtifactDownload.Reason.values()) {
            int expected = reason == ArtifactDownload.Reason.CONTENT_UNAVAILABLE ? 404 : 409;
            if (status == expected && code.equals(reason.name())) {
                return new ArtifactDownload.Failure(reason);
            }
        }
        return switch (status) {
            case 401 -> new AuthException("Worker session authorization expired");
            case 403 -> new AccessDeniedException("Worker denied access to the Run");
            case 404 -> new NotFoundException("Artifact not found");
            case 409 -> new ArtifactDownload.Failure(ArtifactDownload.Reason.GATE_VERSION_CONFLICT);
            default -> unavailable();
        };
    }

    private ArtifactDownload verifiedDownload(HttpResponse<?> response, InputStream stream) {
        try {
            var headers = response.headers();
            if (!headers.firstValue(HttpHeaders.CONTENT_TYPE).filter(MediaType.APPLICATION_OCTET_STREAM_VALUE::equals).isPresent()
                    || headers.firstValue(HttpHeaders.CONTENT_ENCODING).filter(value -> !"identity".equalsIgnoreCase(value)).isPresent()) {
                throw unavailable();
            }
            long size = headers.firstValueAsLong(HttpHeaders.CONTENT_LENGTH).orElseThrow(this::unavailable);
            var attachment = ContentDisposition.parse(headers.firstValue(HttpHeaders.CONTENT_DISPOSITION)
                    .orElseThrow(this::unavailable));
            String filename = attachment.getFilename();
            if (size < 0 || !attachment.isAttachment() || filename == null || filename.isBlank()
                    || filename.equals(".") || filename.equals("..") || filename.matches("(?s).*[\\p{Cntrl}/\\\\:].*")) {
                throw unavailable();
            }
            return new ArtifactDownload(filename, size, new ExactBody(stream, size));
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    /** End of input is successful only at the advertised boundary. Never reopen a partially consumed response. */
    private static final class ExactBody extends FilterInputStream {
        private long remaining;

        private ExactBody(InputStream source, long length) {
            super(source);
            remaining = length;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int count = super.read(b, off, len);
            if (count < 0 && remaining != 0 || count > remaining) {
                throw new EOFException("Incomplete artifact");
            }
            if (count > 0) remaining -= count;
            return count;
        }

        @Override
        public int read() throws IOException {
            var single = new byte[1];
            return read(single) == -1 ? -1 : Byte.toUnsignedInt(single[0]);
        }
    }

    @Override
    public ArtifactContentResult readArtifact(UUID runId, UUID versionId, String authorization) {
        return exchange(runId, "artifact", authorization, ArtifactContentResult.class,
                identity -> new WorkerRunWorkspaceRequest(identity, versionId, null, null));
    }

    @Override
    public boolean tryStreamNodeLog(UUID runId, UUID attemptId, long offset, NodeLogSource source,
            String authorization, OutputStream output) throws IOException {
        var destination = requireDestination(queue.findOwner(runId).flatMap(routes::lookup), authorization);
        String path = WorkerRunWorkspaceRequest.PATH.replace("{runId}", runId.toString()) + "node-log-stream";
        var payload = new WorkerRunWorkspaceRequest(destination.identity(), attemptId, offset, source);
        var request = post(destination.endpoint().resolve(path), authorization, LOG_HEADER_TIMEOUT, payload).build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failure) {
            routes.refreshAfterFailure(destination);
            throw unavailable();
        }
        try (var input = new WorkerLogBody(response.body(), LOG_IDLE_TIMEOUT)) {
            // 404 may mean a missing attempt or an obsolete route. Only 501
            // explicitly declines this operation before the first block.
            if (response.statusCode() == 501) {
                return false;
            }
            if (response.statusCode() != 200) {
                if (WorkerHttpRouteStatus.refreshIfRejected(response, destination, routes)) {
                    throw unavailable();
                }
                throw workerError(response.statusCode(), input.readNBytes(64 * 1024));
            }
            if (response.headers().firstValue("Content-Type")
                    .filter(value -> value.split(";", 2)[0].trim().equalsIgnoreCase("application/x-ndjson")).isEmpty()) {
                throw unavailable();
            }
            input.relayTo(output);
            return true;
        }
    }

    @Override
    public NodeLogResult readNodeLog(UUID runId, UUID attemptId, long offset, NodeLogSource source, String authorization) {
        return exchange(runId, "node-log", authorization, NodeLogResult.class,
                identity -> new WorkerRunWorkspaceRequest(identity, attemptId, offset, source));
    }

    @Override
    public SaveRunFileResult saveFile(UUID runId, String path, String content, String baseHash, String authorization) {
        return exchange(runId, "save-file", authorization, SaveRunFileResult.class,
                identity -> new WorkerRunFileEditRequest(identity.workerId(), identity.incarnationId(), path, content, baseHash));
    }

    @Override
    public String confirmComment(UUID runId, UUID gateId, CreateGateReviewCommentCommand selection, String authorization) {
        return exchange(runId, "confirm-gate-context", authorization, WorkerGateContextRequest.Confirmation.class,
                identity -> new WorkerGateContextRequest(identity.workerId(), identity.incarnationId(), gateId, selection))
                .contextSignature();
    }

    @Override
    public void retry(UUID runId, long expectedRunVersion, User user, String authorization) {
        exchange(runId, "retry", authorization, Void.class,
                identity -> new WorkerRunControlRequest(identity.workerId(), identity.incarnationId(), expectedRunVersion));
    }

    @Override
    public void recover(UUID runId, long expectedRunVersion, User user, String authorization) {
        exchange(runId, "recover", authorization, Void.class,
                identity -> new WorkerRunControlRequest(identity.workerId(), identity.incarnationId(), expectedRunVersion));
    }

    @Override
    public void resume(UUID runId, long expectedRunVersion, User user, String authorization) {
        exchange(runId, "resume", authorization, Void.class,
                identity -> new WorkerRunControlRequest(identity.workerId(), identity.incarnationId(), expectedRunVersion));
    }

    @Override
    public TakeoverResult startTakeover(UUID runId, UUID gateId, StartTakeoverCommand command, String authorization) {
        return exchange(runId, "takeover-start", authorization, TakeoverResult.class,
                identity -> new WorkerTakeoverRequest.Start(identity.workerId(), identity.incarnationId(), gateId, command));
    }

    @Override
    public TakeoverResult completeTakeover(UUID runId, UUID gateId, CompleteTakeoverCommand command, String authorization) {
        return exchange(runId, "takeover-complete", authorization, TakeoverResult.class,
                identity -> new WorkerTakeoverRequest.Complete(identity.workerId(), identity.incarnationId(), gateId, command));
    }

    @Override
    public void retryPublish(UUID runId, long expectedRunVersion, User user, String authorization) {
        exchange(runId, "retry-publish", authorization, Void.class,
                identity -> new WorkerRunControlRequest(identity.workerId(), identity.incarnationId(), expectedRunVersion));
    }

    @Override
    public BenchmarkSourceHealth inspectSource(UUID runId, Identity expectedOwner, long sourceVersion, List<String> aliases,
            String authorization) {
        return exchange(runId, WorkerBenchmarkSourceRequest.OPERATION_PATH, authorization,
                BenchmarkSourceHealth.class, identity -> {
                    if (!expectedOwner.equals(identity)) {
                        if (expectedOwner.workerId().equals(identity.workerId())) {
                            routes.refreshAfterMismatch(identity);
                        }
                        throw unavailable();
                    }
                    return new WorkerBenchmarkSourceRequest(identity, sourceVersion, aliases);
                });
    }

    @Override
    public BenchmarkJudgeLogChunk readLog(String workerId, UUID benchmarkId, UUID caseId, UUID evaluationId,
            String source, long offset, String authorization) {
        String path = WorkerBenchmarkJudgeLogRequest.PATH.replace("{runId}", benchmarkId.toString())
                .replace("{caseId}", caseId.toString()).replace("{evaluationId}", evaluationId.toString());
        String credential = authorization == null ? requestAuthorization() : authorization;
        return exchangeOnRoute(routes.lookup(workerId), path, credential, null, BenchmarkJudgeLogChunk.class,
                identity -> new WorkerBenchmarkJudgeLogRequest(
                        identity.workerId(), identity.incarnationId(), source, offset));
    }

    private static String requestAuthorization() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return attributes.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.isAuthenticated() && authentication.getCredentials() instanceof String token
                ? "Bearer " + token : null;
    }

    private <T> T exchange(UUID runId, String operation, String authorization, Class<T> resultType,
            Function<Identity, ?> payloadFactory) {
        return exchange(runId, operation, authorization, null, resultType, payloadFactory);
    }

    <T> T exchange(UUID runId, String operation, String authorization, String idempotencyKey, Class<T> resultType,
            Function<Identity, ?> payloadFactory) {
        var principal = ownerPrincipal(authorization, idempotencyKey);
        if (principal != null) {
            return ownerRead(runId, operation, principal, resultType, payloadFactory);
        }
        String path = WorkerRunWorkspaceRequest.PATH.replace("{runId}", runId.toString()) + operation;
        return exchangeOnRoute(queue.findOwner(runId).flatMap(routes::lookup), path, authorization, idempotencyKey,
                resultType, payloadFactory);
    }

    private ApiKeyPrincipal ownerPrincipal(String authorization, String idempotencyKey) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof ApiKeyPrincipal principal) {
            if (!authentication.isAuthenticated() || principal.keyType() != ApiKeyActor.Type.USER
                    || ownerProof == null || authorization != null || idempotencyKey != null) {
                throw new AccessDeniedException("Worker owner read denied");
            }
            return principal;
        }
        if (authorization != null && authorization.startsWith("ApiKey ")) {
            throw new AccessDeniedException("External credentials cannot be forwarded");
        }
        return null;
    }

    private <T> T ownerRead(UUID runId, String operation, ApiKeyPrincipal principal, Class<T> resultType,
                            Function<Identity, ?> payloadFactory) {
        String path = WorkerRunWorkspaceRequest.PATH.replace("{runId}", runId.toString()) + operation;
        for (int attempt = 0; attempt < 2; attempt++) {
            var destination = requireOwner(runId);
            try {
                var request = signedRead(destination, path, principal, payloadFactory.apply(destination.identity()));
                var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() == 200) {
                    return mapper.readValue(response.body(), resultType);
                }
                if (response.statusCode() == 503 && WorkerHttpRouteStatus.refreshIfRejected(response, destination, routes)) {
                    // The owner refused before reading. Re-resolve the Run and repeat access checks only once.
                    continue;
                }
                throw workerError(response.statusCode(), response.body());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw unavailable();
            } catch (IOException failure) {
                routes.refreshAfterFailure(destination);
                throw unavailable();
            }
        }
        throw unavailable();
    }

    private HttpRequest signedRead(Route destination, String path, ApiKeyPrincipal principal, Object payload)
            throws JsonProcessingException {
        byte[] body = mapper.writeValueAsBytes(payload);
        String proof = ownerProof.sign(principal, path, body);
        return WorkerHttpProtocol.request(destination.endpoint().resolve(path))
                .timeout(REQUEST_TIMEOUT)
                .header(HttpHeaders.AUTHORIZATION, proof)
                .header(HttpHeaders.CONTENT_TYPE, "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
    }

    private Route requireOwner(UUID runId) {
        return requireHttpRoute(queue.findOwner(runId).flatMap(routes::lookup));
    }

    private <T> T exchangeOnRoute(Optional<Route> availableRoute,
            String path, String authorization, String idempotencyKey, Class<T> resultType, Function<Identity, ?> payloadFactory) {
        var destination = requireDestination(availableRoute, authorization);
        URI endpoint = destination.endpoint();
        var identity = destination.identity();
        try {
            var payload = payloadFactory.apply(identity);
            var builder = post(endpoint.resolve(path), authorization, REQUEST_TIMEOUT, payload);
            if (idempotencyKey != null) {
                builder.header("Idempotency-Key", idempotencyKey);
            }
            var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 204 && resultType == Void.class) {
                return null;
            }
            if (response.statusCode() == 200) {
                return mapper.readValue(response.body(), resultType);
            }
            if (WorkerHttpRouteStatus.refreshIfRejected(response, destination, routes)) {
                throw unavailable();
            }
            throw workerError(response.statusCode(), response.body());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        } catch (IOException failure) {
            routes.refreshAfterFailure(destination);
            throw unavailable();
        }
    }

    private Route requireDestination(Optional<Route> availableRoute, String authorization) {
        if (authorization == null || authorization.isBlank()) {
            throw new AuthException("A user credential is required for worker I/O");
        }
        return requireHttpRoute(availableRoute);
    }

    private Route requireHttpRoute(Optional<Route> availableRoute) {
        var destination = availableRoute
                .filter(route -> route.state() == State.READY || route.state() == State.DRAINING)
                .orElseThrow(this::unavailable);
        URI endpoint = destination.endpoint();
        if (!isHttpEndpoint(endpoint)) {
            throw unavailable();
        }
        return destination;
    }

    private static boolean isHttpEndpoint(URI endpoint) {
        return endpoint.getHost() != null && endpoint.getUserInfo() == null
                && ("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()));
    }

    private HttpRequest.Builder post(URI uri, String authorization, Duration timeout, Object payload)
            throws JsonProcessingException {
        return WorkerHttpProtocol.request(uri)
                .timeout(timeout)
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header(HttpHeaders.CONTENT_TYPE, "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload)));
    }

    private RuntimeException workerError(int status, byte[] body) throws IOException {
        return switch (status) {
            case 400 -> new ValidationException(readWorkerMessage(body));
            case 401 -> new AuthException("Worker session authorization expired");
            case 403 -> new AccessDeniedException("Worker denied access to the Run");
            case 404 -> new NotFoundException(readWorkerMessage(body));
            case 409 -> new ConflictException(readWorkerMessage(body));
            default -> unavailable();
        };
    }

    private String readWorkerMessage(byte[] body) throws IOException {
        return mapper.readTree(body).path("error").path("message").asText("Worker request failed");
    }

    private RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("The assigned Run worker is unavailable");
    }
}
