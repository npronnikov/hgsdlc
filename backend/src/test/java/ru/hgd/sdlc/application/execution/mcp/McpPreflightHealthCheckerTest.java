package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.settings.mcp.McpConnectionCheckResult;
import ru.hgd.sdlc.application.settings.mcp.McpConnectionChecker;
import ru.hgd.sdlc.application.settings.mcp.McpServerSecretRepository;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

class McpPreflightHealthCheckerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void stdioSettingSkipsHealthCheck() {
        McpConnectionChecker checker = Mockito.mock(McpConnectionChecker.class);
        McpPreflightHealthChecker healthChecker = new McpPreflightHealthChecker(
                checker, Mockito.mock(McpServerSecretRepository.class));

        McpConnectionCheckResult result = healthChecker.check(new McpSettingsResolver.ResolvedSetting(
                "local", McpTransport.STDIO,
                read("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\"}}"), List.of()));

        Assertions.assertNull(result);
        Mockito.verifyNoInteractions(checker);
    }

    @Test
    void resultCachedWithinTtl() {
        AtomicInteger calls = new AtomicInteger();
        McpConnectionChecker checker = Mockito.mock(McpConnectionChecker.class);
        Mockito.when(checker.check(Mockito.anyString(), Mockito.anyMap())).thenAnswer(invocation -> {
            calls.incrementAndGet();
            return McpConnectionCheckResult.ok(McpConnectionCheckResult.Mode.LEGACY, "2025-06-18");
        });
        MutableClock clock = new MutableClock(Instant.now());
        McpPreflightHealthChecker healthChecker = new McpPreflightHealthChecker(
                checker, Mockito.mock(McpServerSecretRepository.class), clock);
        McpSettingsResolver.ResolvedSetting setting = httpSetting();

        healthChecker.check(setting);
        healthChecker.check(setting);
        Assertions.assertEquals(1, calls.get());

        clock.advance(Duration.ofSeconds(61));
        healthChecker.check(setting);
        Assertions.assertEquals(2, calls.get());
    }

    @Test
    void networkFailureResultIsPropagated() {
        McpConnectionChecker checker = Mockito.mock(McpConnectionChecker.class);
        Mockito.when(checker.check(Mockito.anyString(), Mockito.anyMap()))
                .thenReturn(McpConnectionCheckResult.failed(McpConnectionCheckResult.ErrorCode.NETWORK, "timeout"));
        McpPreflightHealthChecker healthChecker = new McpPreflightHealthChecker(
                checker, Mockito.mock(McpServerSecretRepository.class));

        McpConnectionCheckResult result = healthChecker.check(httpSetting());

        Assertions.assertNotNull(result);
        Assertions.assertTrue(result.isNetworkError());
    }

    private McpSettingsResolver.ResolvedSetting httpSetting() {
        return new McpSettingsResolver.ResolvedSetting(
                "docs", McpTransport.STREAMABLE_HTTP,
                read("{\"connection\":{\"type\":\"STREAMABLE_HTTP\",\"url\":\"https://mcp.example.com/mcp\",\"auth\":{\"type\":\"NONE\"}}}"),
                List.of());
    }

    private com.fasterxml.jackson.databind.JsonNode read(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
