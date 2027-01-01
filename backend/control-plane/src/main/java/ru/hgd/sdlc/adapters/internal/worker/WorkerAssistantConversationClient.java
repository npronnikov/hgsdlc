package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.async.CallableProcessingInterceptor;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.adapters.http.ApiError;
import ru.hgd.sdlc.adapters.rest.useractivity.ActivityStreamOutcome;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantTurns.Reply;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerAddress;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import ru.hgd.sdlc.application.assistant.port.in.AssistantContexts;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

@Component
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
public class WorkerAssistantConversationClient {
    private final ObjectMapper mapper;
    private final HttpServletRequest caller;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    WorkerAssistantConversationClient(ObjectMapper mapper, HttpServletRequest caller) {
        this.mapper = mapper;
        this.caller = caller;
    }

    public AssistantContexts.Preview preview(OwnerAddress owner, ChatContext context) {
        return read(owner, null, "preview", context, null, AssistantContexts.Preview.class);
    }

    public Reply chat(OwnerAddress owner, UUID id, ChatContext context, String key) {
        return read(owner, id, "chat", context, key, Reply.class);
    }

    public AssistantChatModels models(OwnerAddress owner, UUID id) {
        return read(owner, id, "models", null, null, AssistantChatModels.class);
    }

    public StreamingResponseBody stream(OwnerAddress owner, UUID id, ChatContext context, String key) {
        InputStream upstream = request(owner, id, "stream", context, key,
                MediaType.APPLICATION_NDJSON_VALUE + ", " + MediaType.APPLICATION_JSON_VALUE);
        try {
            WebAsyncUtils.getAsyncManager(caller).registerCallableInterceptor(this, new CallableProcessingInterceptor() {
                @Override
                public <T> void afterCompletion(NativeWebRequest request, Callable<T> task) {
                    close(upstream);
                }

                @Override
                public <T> Object handleTimeout(NativeWebRequest request, Callable<T> task) {
                    close(upstream);
                    return RESULT_NONE;
                }

                @Override
                public <T> Object handleError(NativeWebRequest request, Callable<T> task, Throwable failure) {
                    close(upstream);
                    return RESULT_NONE;
                }
            });
        } catch (RuntimeException failure) {
            close(upstream);
            throw failure;
        }
        return output -> {
            // Поток отвечает 200: исход хода называет его терминальная строка — она остаётся в запросе журнала действий.
            try (upstream; OutputStream tracked = new ActivityStreamOutcome.TrackedOutput(output, caller)) {
                byte[] buffer = new byte[8192];
                int length;
                while ((length = upstream.read(buffer)) != -1) {
                    tracked.write(buffer, 0, length);
                    tracked.flush();
                }
            }
        };
    }

    private <T> T read(OwnerAddress owner, UUID id, String path, ChatContext context, String key, Class<T> type) {
        try (InputStream body = request(owner, id, path, context, key, MediaType.APPLICATION_JSON_VALUE)) {
            return mapper.readValue(body, type);
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    private InputStream request(OwnerAddress owner, UUID id, String action, ChatContext context, String key, String accept) {
        String credential = caller.getHeader(HttpHeaders.AUTHORIZATION);
        if (credential == null || credential.isBlank()) {
            throw new AuthException("A user credential is required for worker I/O");
        }
        URI endpoint = owner.endpoint();
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null
                || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))) {
            throw unavailable();
        }
        String path = "preview".equals(action) ? WorkerAssistantConversationRequest.PREVIEW
                : WorkerAssistantConversationRequest.PATH.replace("{id}", id.toString()) + action;
        var payload = new WorkerAssistantConversationRequest(owner.identity().workerId(),
                owner.identity().incarnationId(), context, key);
        try {
            var request = WorkerHttpProtocol.request(endpoint.resolve(path))
                    .timeout(Duration.ofMinutes(15))
                    .header(HttpHeaders.AUTHORIZATION, credential)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .header(HttpHeaders.ACCEPT, accept)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() == 200 || response.statusCode() == 204) {
                return response.body();
            }
            try (var body = response.body()) {
                throw workerError(response.statusCode(), body);
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    private RuntimeException workerError(int status, InputStream body) throws IOException {
        var error = mapper.readValue(body, ApiError.class).error();
        if (status == 503 && error != null && error.code() != null
                && (error.code().startsWith("ACP_") || "acp_error".equals(error.code()))) {
            return new AcpRuntimeException(error.code(), error.message(),
                    error.details() == null ? Map.of() : error.details());
        }
        if (error == null || error.message() == null) {
            return unavailable();
        }
        return switch (status) {
            case 400 -> new ValidationException(error.message());
            case 401 -> new AuthException(error.message());
            case 403 -> new AccessDeniedException(error.message());
            case 404 -> new NotFoundException(error.message());
            case 409 -> new ConflictException(error.message());
            case 429 -> new AcpRuntimeException(error.code(), error.message(),
                    error.details() == null ? Map.of() : error.details());
            default -> unavailable();
        };
    }

    private static void close(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // An already closed socket has no remaining resources.
        }
    }

    private RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("The assigned assistant worker is unavailable");
    }
}
