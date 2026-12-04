package ru.hgd.sdlc.worker.infrastructure;

import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import ru.hgd.sdlc.worker.application.port.out.WorkerRoutingPort;
import ru.hgd.sdlc.worker.application.result.FileView;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Binding;

@Component
public class RoutingRunWorkerAdapter implements WorkerRoutingPort {
    private final RestClient client;

    public RoutingRunWorkerAdapter(@Value("${lab.internal-token}") String token) {
        var http = java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(2));
        client = RestClient.builder().requestFactory(factory).defaultHeader("Authorization", "Bearer " + token).build();
    }

    /** Transport/HTTP failures end this delivery. The owner's periodic scan can pick up the persisted command. */
    @Override
    public void wake(UUID runId, Binding owner) {
        if (!owner.available()) return;
        try {
            client.post().uri(owner.url().resolve("/internal/worker/runs/" + runId + "/wake"))
                    .contentType(MediaType.APPLICATION_JSON).body(owner.assignment()).retrieve().toBodilessEntity();
        } catch (RestClientException lostWake) {
            // The persisted work is picked up on the next owner scan.
        }
    }

    /**
     * Owner HTTP 4xx is propagated with the same status. Transport failures and HTTP 5xx become LabException 503.
     * The calling controller passes these errors to LabErrorHandlerAdapter.lab.
     */
    @Override
    public FileView read(UUID runId, Binding owner, String path) {
        if (!owner.available()) throw LabException.unavailable("Owner is unavailable");
        try {
            return client.post().uri(owner.url().resolve("/internal/worker/runs/" + runId + "/file"))
                    .contentType(MediaType.APPLICATION_JSON).body(new ReadRequest(owner.assignment(), path)).retrieve().body(FileView.class);
        } catch (RestClientResponseException error) {
            int code = error.getStatusCode().value();
            if (code >= 400 && code < 500) throw new LabException(code, "Owner rejected file read");
            throw LabException.unavailable("Owner cannot serve the file");
        } catch (RestClientException error) {
            throw LabException.unavailable("Cannot reach file owner");
        }
    }

    public record ReadRequest(Assignment assignment, String path) {}
}
