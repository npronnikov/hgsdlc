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
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.settings.CatalogOwnerUnavailableException;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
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
public class CatalogOwnerHttp {
    private final WorkerRegistryRepository registry;
    private final SettingsRepository settings;
    private final HttpServletRequest caller;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    CatalogOwnerHttp(WorkerRegistryRepository registry, SettingsRepository settings, HttpServletRequest caller,
            ObjectMapper mapper) {
        this.registry = registry;
        this.settings = settings;
        this.caller = caller;
        this.mapper = mapper;
    }

    <T> T post(String path, Function<Identity, ?> payload, Class<T> resultType) {
        String credential = caller.getHeader(HttpHeaders.AUTHORIZATION);
        if (credential == null || credential.isBlank()) {
            throw new AuthException("A user credential is required for catalog operations");
        }
        try {
            var owner = registry.findReadyCatalogOwner(WorkerScheduleTimers.heartbeatStaleAfter(settings::findById))
                    .orElseThrow(CatalogOwnerUnavailableException::new);
            var endpoint = owner.endpoint();
            if (endpoint.getHost() == null || endpoint.getUserInfo() != null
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
                case 404 -> throw missingCatalogResource(path, response);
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

    private RuntimeException missingCatalogResource(String path, HttpResponse<byte[]> response) throws IOException {
        // The worker protocol interceptor marks mapped handlers. An older worker can own the mirror
        // without exposing a catalog operation, which is an unavailable capability, not a missing version.
        if (WorkerCatalogPublicationRequest.PATH.equals(path)
                && response.headers().firstValue(WorkerHttpProtocol.VERSION_HEADER)
                        .filter(WorkerHttpProtocol.VERSION::equals).isEmpty()) {
            return new CatalogOwnerUnavailableException();
        }
        return new NotFoundException(readMessage(response));
    }

    private String readMessage(HttpResponse<byte[]> response) throws IOException {
        return mapper.readTree(response.body()).path("error").path("message").asText("Catalog operation failed");
    }
}
