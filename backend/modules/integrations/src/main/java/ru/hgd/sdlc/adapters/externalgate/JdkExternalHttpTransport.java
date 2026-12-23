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
import java.util.Locale;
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
        boolean redirected = false;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(request.url()))
                    .timeout(timeout)
                    .version(HttpClient.Version.HTTP_1_1);
            if (request.headers() != null) {
                request.headers().forEach(builder::header);
            }
            String method = request.method() == null ? "GET" : request.method().toUpperCase(Locale.ROOT);
            if ("GET".equals(method)) {
                builder.GET();
            } else {
                builder.method(method, HttpRequest.BodyPublishers.ofString(request.body() == null ? "" : request.body()));
            }
            HttpRequest initial = builder.build();
            long start = System.nanoTime();
            var response = httpClient.send(initial, HttpResponse.BodyHandlers.ofInputStream());
            URI target = redirectTarget(response);
            if (target != null) {
                // Один переход в пределах исходного таймаута. Второй ответ получает провайдер как есть.
                redirected = true;
                response.body().close();
                Duration remaining = timeout.minusNanos(System.nanoTime() - start);
                if (!remaining.isPositive()) throw new HttpTimeoutException("redirect timeout");
                boolean seeOther = response.statusCode() == 303;
                var next = HttpRequest.newBuilder(initial, (name, value) -> !seeOther
                        || name.equalsIgnoreCase("Authorization") || name.equalsIgnoreCase("PRIVATE-TOKEN"))
                        .uri(target).timeout(remaining);
                if (seeOther) next.GET();
                response = httpClient.send(next.build(), HttpResponse.BodyHandlers.ofInputStream());
            }
            // JDK отдаёт имена заголовков в нижнем регистре — делаем lookup
            // регистронезависимым, провайдеры читают канонические имена (Location и т.п.)
            Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            response.headers().map().forEach((name, values) -> {
                if (!values.isEmpty()) {
                    headers.put(name, values.get(0));
                }
            });
            return new ExternalGateHttpResponse(response.statusCode(), headers,
                    readCapped(response.body(), properties.getMaxResponseBytes()), target == null ? null : target.getRawPath());
        } catch (HttpTimeoutException ex) {
            throw new ExternalGateTransportException("response timeout: " + ExternalGateRedactor.safeUrl(request.url()), true, null);
        } catch (SocketTimeoutException ex) {
            throw new ExternalGateTransportException("socket timeout: " + ExternalGateRedactor.safeUrl(request.url()), true, null);
        } catch (ConnectException | UnknownHostException ex) {
            // После редиректа первый запрос уже дошёл до сервера. Повторять trigger нельзя.
            throw new ExternalGateTransportException("connection failed: " + ExternalGateRedactor.safeUrl(request.url()), redirected, null);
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
            throw new ExternalGateTransportException("invalid url: " + ExternalGateRedactor.safeUrl(request.url()), redirected, null);
        }
    }

    private static URI redirectTarget(HttpResponse<?> response) {
        int status = response.statusCode();
        if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) return null;
        var locations = response.headers().allValues("Location");
        if (locations.size() != 1 || locations.getFirst().isBlank()) return null;
        URI source = response.uri();
        String location = locations.getFirst();
        try {
            // URI.resolve("?query") в JDK удаляет последний сегмент пути.
            URI target = location.startsWith("?")
                    ? URI.create(source.toString().split("[?#]", 2)[0] + location)
                    : source.resolve(location);
            if (target.getHost() == null || !target.getHost().equalsIgnoreCase(source.getHost())
                    || target.getRawUserInfo() != null || target.getRawFragment() != null
                    || target.equals(source)) return null;
            boolean sameOrigin = source.getScheme().equalsIgnoreCase(target.getScheme()) && port(source) == port(target);
            boolean upgrade = "http".equalsIgnoreCase(source.getScheme()) && port(source) == 80
                    && "https".equalsIgnoreCase(target.getScheme()) && port(target) == 443;
            return sameOrigin || upgrade ? target : null;
        } catch (IllegalArgumentException invalidLocation) {
            return null;
        }
    }

    private static int port(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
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
