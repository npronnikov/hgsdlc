package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.application.settings.CatalogOwnerUnavailableException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.Function;

@Component
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
class CatalogOwnerHttp {
    private final CatalogMirrorAccess mirror;
    private final HttpServletRequest caller;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    CatalogOwnerHttp(CatalogMirrorAccess mirror, HttpServletRequest caller, ObjectMapper mapper) {
        this.mirror = mirror;
        this.caller = caller;
        this.mapper = mapper;
    }

    <T> T post(String path, Function<Identity, ?> payload, Class<T> resultType) {
        String credential = caller.getHeader(HttpHeaders.AUTHORIZATION);
        if (credential == null || credential.isBlank()) {
            throw new AuthException("A user credential is required for catalog operations");
        }
        try {
            var owner = mirror.readyOwner().orElseThrow(CatalogOwnerUnavailableException::new);
            var endpoint = owner.endpoint();
            if (endpoint.getUserInfo() != null
                    || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))) {
                throw new CatalogOwnerUnavailableException();
            }
            var request = WorkerHttpProtocol.request(endpoint.resolve(path))
                    .timeout(Duration.ofMinutes(15))
                    .header(HttpHeaders.AUTHORIZATION, credential)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload.apply(owner.identity()))))
                    .build();
            // The next call resolves the latest incarnation. A failed response can follow a completed mutation.
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            return switch (response.statusCode()) {
                case 200 -> mapper.readValue(response.body(), resultType);
                case 400 -> throw new ValidationException(readMessage(response));
                case 404 -> throw new NotFoundException(readMessage(response));
                case 409 -> throw new ConflictException(readMessage(response));
                case 401 -> throw new AuthException("Worker session authorization expired");
                case 403 -> throw new AccessDeniedException("Worker denied access to the catalog operation");
                default -> throw new CatalogOwnerUnavailableException();
            };
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new CatalogOwnerUnavailableException();
        } catch (IOException | DataAccessException unavailable) {
            throw new CatalogOwnerUnavailableException();
        }
    }

    private String readMessage(HttpResponse<byte[]> response) throws IOException {
        return mapper.readTree(response.body()).path("error").path("message").asText("Catalog operation failed");
    }
}
