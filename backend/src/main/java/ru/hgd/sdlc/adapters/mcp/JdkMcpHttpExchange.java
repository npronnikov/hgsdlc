package ru.hgd.sdlc.adapters.mcp;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.mcp.McpHttpExchangePort;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * JDK-реализация HTTP-обмена для MCP health-check. Таймаут фиксированный,
 * тело читается целиком с потолком — health-check не должен зависать на
 * медленных SSE-стримах (наши probe-запросы всегда ожидают JSON-ответ).
 */
@Component
public class JdkMcpHttpExchange implements McpHttpExchangePort {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @Override
    public McpHttpResponse execute(McpHttpRequest request) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(request.url()))
                    .timeout(REQUEST_TIMEOUT)
                    .version(HttpClient.Version.HTTP_1_1)
                    .POST(HttpRequest.BodyPublishers.ofString(request.jsonBody() == null ? "" : request.jsonBody()));
            if (request.headers() != null) {
                request.headers().forEach(builder::header);
            }
            HttpResponse<String> response = httpClient.send(
                    builder.build(),
                    HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8)
            );
            String contentType = response.headers().firstValue("Content-Type").orElse("");
            return new McpHttpResponse(response.statusCode(), contentType, response.body(), response.headers().map());
        } catch (java.net.http.HttpTimeoutException | java.net.SocketTimeoutException
                 | ConnectException | UnknownHostException ex) {
            throw new McpNetworkException("MCP health-check network failure: " + ex.getMessage(), ex);
        } catch (IOException ex) {
            throw new McpNetworkException("MCP health-check transport failure: " + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new McpNetworkException("MCP health-check interrupted", ex);
        } catch (IllegalArgumentException ex) {
            throw new McpNetworkException("MCP health-check invalid url: " + request.url(), ex);
        }
    }
}
