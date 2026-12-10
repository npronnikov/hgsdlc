package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.application.settings.CatalogOwnerUnavailableException;
import ru.hgd.sdlc.application.settings.CatalogService.RepairMode;
import ru.hgd.sdlc.application.settings.CatalogService.RepairResult;
import ru.hgd.sdlc.application.settings.command.RepairCatalogCommand;
import ru.hgd.sdlc.application.settings.port.in.CatalogRepairUseCase;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Component
@Primary
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
class WorkerCatalogRepairClient implements CatalogRepairUseCase {
    private final CatalogMirrorAccess mirror;
    private final HttpServletRequest caller;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    WorkerCatalogRepairClient(CatalogMirrorAccess mirror, HttpServletRequest caller, ObjectMapper mapper) {
        this.mirror = mirror;
        this.caller = caller;
        this.mapper = mapper;
    }

    @Override
    public RepairResult repairCatalog(RepairCatalogCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        String mode = RepairMode.from(command.mode()).apiValue();
        String credential = caller.getHeader(HttpHeaders.AUTHORIZATION);
        if (credential == null || credential.isBlank()) {
            throw new AuthException("A user credential is required for catalog repair");
        }
        try {
            var owner = mirror.readyOwner().orElseThrow(CatalogOwnerUnavailableException::new);
            var endpoint = owner.endpoint();
            if (endpoint.getUserInfo() != null
                    || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))) {
                throw new CatalogOwnerUnavailableException();
            }
            var identity = owner.identity();
            var payload = new WorkerCatalogRepairRequest(identity.workerId(), identity.incarnationId(), mode);
            var request = HttpRequest.newBuilder(endpoint.resolve(WorkerCatalogRepairRequest.PATH))
                    .timeout(Duration.ofMinutes(15))
                    .header(HttpHeaders.AUTHORIZATION, credential)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload)))
                    .build();
            // The next call resolves the latest incarnation. Never replay a possibly completed repair.
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            return switch (response.statusCode()) {
                case 200 -> mapper.readValue(response.body(), RepairResult.class);
                case 400 -> throw new ValidationException(mapper.readTree(response.body()).path("error").path("message")
                        .asText("Catalog repair request failed validation"));
                case 401 -> throw new AuthException("Worker session authorization expired");
                case 403 -> throw new AccessDeniedException("Worker denied access to catalog repair");
                default -> throw new CatalogOwnerUnavailableException();
            };
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new CatalogOwnerUnavailableException();
        } catch (IOException | DataAccessException unavailable) {
            throw new CatalogOwnerUnavailableException();
        }
    }
}
