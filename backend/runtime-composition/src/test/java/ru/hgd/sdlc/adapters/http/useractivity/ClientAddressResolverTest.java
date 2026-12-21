package ru.hgd.sdlc.adapters.http.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.ClientAddressResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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
                .withMessageContaining("audit.user-activity.trusted-proxies")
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

    private static ClientAddressResolver resolver(List<String> trustedProxies) {
        return new ClientAddressResolver(trustedProxies);
    }
}
