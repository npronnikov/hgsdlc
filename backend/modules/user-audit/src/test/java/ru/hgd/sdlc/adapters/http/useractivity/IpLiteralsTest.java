package ru.hgd.sdlc.adapters.http.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.IpLiterals;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class IpLiteralsTest {

    @ParameterizedTest
    @MethodSource("literals")
    void acceptsIpLiterals(String value) {
        assertThat(IpLiterals.isIpLiteral(value)).isTrue();
    }

    @ParameterizedTest
    @MethodSource("notLiterals")
    void rejectsEverythingElse(String value) {
        assertThat(IpLiterals.isIpLiteral(value)).isFalse();
    }

    static Stream<String> literals() {
        return Stream.of(
                "0.0.0.0", "127.0.0.1", "255.255.255.255", "01.02.03.04", "203.0.113.7",
                "::", "::1", "fe80::", "2001:db8::8:800:200c:417a", "2001:0db8:85a3:0000:0000:8a2e:0370:7334",
                "1::", "1:2:3:4:5:6:7::", "::1:2:3:4:5:6:7", "1:2:3:4:5:6::8",
                "::ffff:192.168.1.1", "::192.168.1.1", "64:ff9b::192.0.2.33", "0:0:0:0:0:ffff:192.168.1.1",
                "FE80::1", "2001:DB8::1");
    }

    static Stream<String> notLiterals() {
        return Stream.of(
                "", "1.2.3", "1.2.3.4.5", "256.0.0.1", "1.2.3.x", "1.2.3.4.", " 1.2.3.4", "1.2.3.4:80",
                "１.２.３.４", "①.②.③.④", "localhost", "example.com",
                ":", ":::", "1::2::3", "1:2:3:4:5:6:7:8:9", "1:2:3:4:5:6:7:8::", "1:2:3:4:5:6:7::8",
                "12345::", "fe80::1%eth0", "::ffff:1.2.3.256", "1.2.3.4::5", "1:", ":1", "1:::2");
    }
}
