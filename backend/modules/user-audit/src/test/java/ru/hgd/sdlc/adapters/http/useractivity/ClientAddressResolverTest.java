package ru.hgd.sdlc.adapters.http.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.ClientAddressResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class ClientAddressResolverTest {

    private static final List<String> DOCKER_NETWORK = List.of("172.16.0.0/12");

    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @Test
    void peerAddressIsUsedWhenNoProxyIsTrusted() {
        request.setRemoteAddr("172.18.0.3");
        request.addHeader("X-Forwarded-For", "203.0.113.7");

        assertThat(resolver(List.of()).resolve(request)).isEqualTo("172.18.0.3");
    }

    @Test
    void headerIsIgnoredFromUntrustedPeer() {
        request.setRemoteAddr("198.51.100.4");
        request.addHeader("X-Forwarded-For", "203.0.113.7");

        assertThat(resolver(DOCKER_NETWORK).resolve(request)).isEqualTo("198.51.100.4");
    }

    @Test
    void trustedProxyYieldsTheRightmostForwardedAddress() {
        request.setRemoteAddr("172.18.0.3");
        request.addHeader("X-Forwarded-For", "203.0.113.7, 198.51.100.9");

        assertThat(resolver(DOCKER_NETWORK).resolve(request)).isEqualTo("198.51.100.9");
    }

    @Test
    void forgedAddressesLeftOfTheProxyEntryAreNeverUsed() {
        request.setRemoteAddr("172.18.0.3");
        // клиент прислал «X-Forwarded-For: 1.2.3.4», прокси дописал настоящий адрес справа
        request.addHeader("X-Forwarded-For", "1.2.3.4, 10.9.8.7, 198.51.100.9");

        assertThat(resolver(DOCKER_NETWORK).resolve(request)).isEqualTo("198.51.100.9");
    }

    @Test
    void trustedProxyMayBeASingleAddress() {
        request.setRemoteAddr("10.9.8.7");
        request.addHeader("X-Forwarded-For", "203.0.113.7");

        assertThat(resolver(List.of("10.9.8.7")).resolve(request)).isEqualTo("203.0.113.7");
    }

    @Test
    void trustedProxyWithoutTheHeaderFallsBackToItsOwnAddress() {
        request.setRemoteAddr("172.18.0.3");

        assertThat(resolver(DOCKER_NETWORK).resolve(request)).isEqualTo("172.18.0.3");
    }

    @ParameterizedTest
    @ValueSource(strings = {"203.0.113.7, unknown", "203.0.113.7, ", "203.0.113.7, <script>", "203.0.113.7, 999.1.1.1",
            "203.0.113.7, fe80::1%eth0"})
    void garbageInTheRightmostEntryFallsBackToTheProxyAddress(String header) {
        request.setRemoteAddr("172.18.0.3");
        request.addHeader("X-Forwarded-For", header);

        assertThat(resolver(DOCKER_NETWORK).resolve(request)).isEqualTo("172.18.0.3");
    }

    @Test
    void ipv6ProxyAndClientAreSupported() {
        request.setRemoteAddr("fd00::5");
        request.addHeader("X-Forwarded-For", "2001:db8::1");

        assertThat(resolver(List.of("fd00::/8")).resolve(request)).isEqualTo("2001:db8::1");
    }

    @Test
    void missingPeerAddressIsReturnedAsIs() {
        request.setRemoteAddr(null);
        request.addHeader("X-Forwarded-For", "203.0.113.7");

        assertThat(resolver(DOCKER_NETWORK).resolve(request)).isNull();
    }

    @Test
    void blankAndNullEntriesAreIgnored() {
        request.setRemoteAddr("172.18.0.3");

        assertThat(resolver(java.util.Arrays.asList(null, " ", "172.16.0.0/12")).resolve(request))
                .isEqualTo("172.18.0.3");
    }

    @ParameterizedTest
    @ValueSource(strings = {"nginx", "172.16.0.0 /12", "172.16.0.0/", "172.16.0.0/abc", "172.16.0.0/33", "fd00::/129"})
    void invalidTrustedProxyEntryNamesTheProperty(String entry) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> resolver(List.of(entry)))
                .withMessageContaining("user-audit.trusted-proxies")
                .withMessageContaining(entry);
    }

    @ParameterizedTest
    @CsvSource({"172.15.255.255, false", "172.16.0.0, true", "172.18.0.3, true", "172.31.255.255, true", "172.32.0.0, false"})
    void cidrBoundariesAreRespected(String peer, boolean trusted) {
        request.setRemoteAddr(peer);
        request.addHeader("X-Forwarded-For", "203.0.113.7");

        assertThat(resolver(DOCKER_NETWORK).resolve(request))
                .isEqualTo(trusted ? "203.0.113.7" : peer);
    }

    // идентификатор запроса от прокси читается только у доверенного прокси: от прочего адреса заголовок подделает сам клиент
    @Test
    void upstreamRequestIdIsReadOnlyFromATrustedProxy() {
        request.setRemoteAddr("172.18.0.3");
        request.addHeader("X-Request-Id", "edge-7f3a-01");
        assertThat(resolver(DOCKER_NETWORK).upstreamRequestId(request)).isEqualTo("edge-7f3a-01");

        request.setRemoteAddr("198.51.100.4");
        assertThat(resolver(DOCKER_NETWORK).upstreamRequestId(request)).isNull();
        assertThat(resolver(List.of()).upstreamRequestId(request)).isNull();
    }

    @Test
    void upstreamRequestIdWithoutHeaderOrTrustedListIsEmpty() {
        request.setRemoteAddr("172.18.0.3");
        assertThat(resolver(DOCKER_NETWORK).upstreamRequestId(request)).isNull();
        assertThat(resolver(List.of()).isTrustedProxy(request)).isFalse();
        assertThat(resolver(DOCKER_NETWORK).isTrustedProxy(request)).isTrue();
    }

    // в идентификаторе не бывает пробелов, разделителей и управляющих знаков: иначе его нет
    @ParameterizedTest
    @ValueSource(strings = {"two words", "a\tb", "a\nb", "id;DROP TABLE x", "id&next=/admin", "<script>", "",
            "   ", "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx", "ид"})
    void malformedUpstreamRequestIdIsIgnored(String header) {
        request.setRemoteAddr("172.18.0.3");
        request.addHeader("X-Request-Id", header);

        assertThat(resolver(DOCKER_NETWORK).upstreamRequestId(request)).isNull();
    }

    @Test
    void upstreamRequestIdAcceptsTheUsualFormsAndCutsEdgeSpaces() {
        assertThat(ClientAddressResolver.upstreamRequestId("  411ddc75-9d9a-4b8f-1234-5555  ")).isEqualTo("411ddc75-9d9a-4b8f-1234-5555");
        assertThat(ClientAddressResolver.upstreamRequestId("a".repeat(64))).hasSize(64);
        assertThat(ClientAddressResolver.upstreamRequestId((String) null)).isNull();
    }

    // с профилем prod и пустым списком доверенных прокси журнал пишет адрес прокси — об этом предупреждение при старте
    @Test
    void emptyTrustedProxiesWarnInProdOnly() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(ClientAddressResolver.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ClientAddressResolver.warnIfNoTrustedProxy(new MockEnvironment().withProperty("spring.profiles.active", "prod"),
                    List.of());
            ClientAddressResolver.warnIfNoTrustedProxy(new MockEnvironment(), List.of());
            ClientAddressResolver.warnIfNoTrustedProxy(new MockEnvironment().withProperty("spring.profiles.active", "prod"),
                    List.of("172.16.0.0/12"));
            ClientAddressResolver.warnIfNoTrustedProxy(new MockEnvironment().withProperty("spring.profiles.active", "prod"), null);

            assertThat(appender.list).hasSize(2);
            assertThat(appender.list).allSatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("user_activity_trusted_proxies_empty").contains("USER_AUDIT_TRUSTED_PROXIES"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    private static ClientAddressResolver resolver(List<String> trustedProxies) {
        return new ClientAddressResolver(trustedProxies);
    }
}
