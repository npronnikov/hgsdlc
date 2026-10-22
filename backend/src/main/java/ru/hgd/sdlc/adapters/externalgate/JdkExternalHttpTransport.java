package ru.hgd.sdlc.adapters.externalgate;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpRequest;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpResponse;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;

/**
 * JDK HTTP-транспорт ядра. Классификация сбоев: таймаут ответа и обрыв после
 * отправки — requestPossiblySent (повтор триггера небезопасен), отказ соединения —
 * запрос точно не ушёл (безопасный retry). Тело ответа читается с жёстким
 * потолком: враждебный/зависший Jenkins не должен съедать heap.
 */
@Component
public class JdkExternalHttpTransport implements ExternalHttpTransportPort {

    private static final String TRUNCATED_MARKER = "…[truncated]";

    private final ExternalGateProperties properties;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public JdkExternalHttpTransport(ExternalGateProperties properties) {
        this.properties = properties;
    }

    @Override
    public ExternalGateHttpResponse execute(ExternalGateHttpRequest request, Duration timeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(request.url()))
                .timeout(timeout)
                .version(HttpClient.Version.HTTP_1_1);
        if (request.headers() != null) {
            request.headers().forEach(builder::header);
        }
        String method = request.method() == null ? "GET" : request.method().toUpperCase();
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(request.body() == null ? "" : request.body()));
        }
        try {
            HttpResponse<InputStream> response =
                    httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            // JDK отдаёт имена заголовков в нижнем регистре — делаем lookup
            // регистронезависимым, провайдеры читают канонические имена (Location и т.п.)
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            response.headers().map().forEach((name, values) -> {
                if (!values.isEmpty()) {
                    headers.put(name, values.get(0));
                }
            });
            return new ExternalGateHttpResponse(response.statusCode(), headers,
                    readCapped(response.body(), properties.getMaxResponseBytes()));
        } catch (HttpTimeoutException ex) {
            throw new ExternalGateTransportException("response timeout: " + request.url(), true, ex);
        } catch (SocketTimeoutException ex) {
            throw new ExternalGateTransportException("socket timeout: " + request.url(), true, ex);
        } catch (ConnectException | UnknownHostException ex) {
            throw new ExternalGateTransportException("connection failed: " + request.url(), false, ex);
        } catch (IOException ex) {
            throw new ExternalGateTransportException("transport failure: " + request.url(), true, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ExternalGateTransportException("interrupted: " + request.url(), false, ex);
        } catch (IllegalArgumentException ex) {
            throw new ExternalGateTransportException("invalid url: " + request.url(), false, ex);
        }
    }

    private static String readCapped(InputStream body, int maxBytes) throws IOException {
        if (body == null) {
            return null;
        }
        try (body) {
            byte[] raw = body.readNBytes(maxBytes + 1);
            if (raw.length > maxBytes) {
                return new String(raw, 0, maxBytes, StandardCharsets.UTF_8) + TRUNCATED_MARKER;
            }
            return new String(raw, StandardCharsets.UTF_8);
        }
    }
}
