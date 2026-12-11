package ru.hgd.sdlc.adapters.externalgate;

import jakarta.annotation.PreDestroy;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRedactor;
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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JDK HTTP-транспорт ядра. Классификация сбоев: таймаут ответа и обрыв после
 * отправки — requestPossiblySent (повтор триггера небезопасен), отказ соединения —
 * запрос точно не ушёл (безопасный retry). Тело ответа читается с жёстким
 * потолком и под watchdog'ом чтения: враждебный/зависший Jenkins не должен
 * ни съедать heap, ни вешать поток опроса вечным чтением.
 */
@Component
public class JdkExternalHttpTransport implements ExternalHttpTransportPort {

    private static final String TRUNCATED_MARKER = "…[truncated]";

    private final ExternalGateProperties properties;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /**
     * Watchdog чтения тела. java.net.http не имеет read-таймаута: request/connect
     * timeout действуют только до заголовков, а ofInputStream отдаёт тело лениво —
     * trickle-сервер держал readNBytes вечно и клинил единственный поток
     * PollingWorker (умирали опросы и deadline-свипы всех гейтов). Один общий
     * демон-поток закрывает зависший стрим по bodyReadTimeout: закрытие стрима
     * ofInputStream отменяет обмен, заблокированный read вылетает IOException.
     */
    private final ScheduledExecutorService bodyReadWatchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "external-gate-body-read-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    public JdkExternalHttpTransport(ExternalGateProperties properties) {
        this.properties = properties;
    }

    @PreDestroy
    void shutdown() {
        bodyReadWatchdog.shutdownNow();
    }

    @Override
    public ExternalGateHttpResponse execute(ExternalGateHttpRequest request, Duration timeout) {
        try {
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
            throw new ExternalGateTransportException("response timeout: " + ExternalGateRedactor.safeUrl(request.url()), true, null);
        } catch (SocketTimeoutException ex) {
            throw new ExternalGateTransportException("socket timeout: " + ExternalGateRedactor.safeUrl(request.url()), true, null);
        } catch (ConnectException | UnknownHostException ex) {
            throw new ExternalGateTransportException("connection failed: " + ExternalGateRedactor.safeUrl(request.url()), false, null);
        } catch (BodyReadTimeoutException ex) {
            // тело зависло и наш watchdog закрыл стрим; запрос был отправлен —
            // повтор триггера небезопасен, классифицируем как «возможно ушёл»
            throw new ExternalGateTransportException("body read timeout: " + ExternalGateRedactor.safeUrl(request.url()), true, null);
        } catch (IOException ex) {
            throw new ExternalGateTransportException("transport failure: " + ExternalGateRedactor.safeUrl(request.url()), true, null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            // The provider may have accepted the request before the response wait was interrupted.
            throw new ExternalGateTransportException("interrupted: " + ExternalGateRedactor.safeUrl(request.url()), true, null);
        } catch (IllegalArgumentException ex) {
            throw new ExternalGateTransportException("invalid url: " + ExternalGateRedactor.safeUrl(request.url()), false, null);
        }
    }

    private String readCapped(InputStream body, int maxBytes) throws IOException {
        if (body == null) {
            return null;
        }
        AtomicBoolean timedOut = new AtomicBoolean(false);
        long timeoutMs = properties.getBodyReadTimeout() == null
                ? 0
                : properties.getBodyReadTimeout().toMillis();
        ScheduledFuture<?> watchdog = timeoutMs > 0
                ? bodyReadWatchdog.schedule(() -> {
                    timedOut.set(true);
                    try {
                        body.close();
                    } catch (IOException ignored) {
                        // стрим уже мёртв — не важно
                    }
                }, timeoutMs, TimeUnit.MILLISECONDS)
                : null;
        try (body) {
            byte[] raw = body.readNBytes(maxBytes + 1);
            if (raw.length > maxBytes) {
                return new String(raw, 0, maxBytes, StandardCharsets.UTF_8) + TRUNCATED_MARKER;
            }
            return new String(raw, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            if (timedOut.get()) {
                // стрим закрыл наш watchdog, а не сетевой сбой
                throw new BodyReadTimeoutException(ex);
            }
            throw ex;
        } finally {
            // чтение завершилось (успех/сбой) — таймаут больше не выстрелит;
            // уже начавшееся закрытие безвредно: close() идемпотентен
            if (watchdog != null) {
                watchdog.cancel(false);
            }
        }
    }

    /** Маркер: IOException породил watchdog-таймаут чтения тела, а не сеть. */
    private static final class BodyReadTimeoutException extends IOException {
        BodyReadTimeoutException(IOException cause) {
            super(cause);
        }
    }
}
