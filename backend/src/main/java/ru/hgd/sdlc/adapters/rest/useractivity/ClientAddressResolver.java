package ru.hgd.sdlc.adapters.rest.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.util.matcher.IpAddressMatcher;

import java.util.List;

/**
 * IP пользователя для журнала действий. Адрес берётся из соединения с бэкендом, а для
 * запроса от доверенного обратного прокси — из X-Forwarded-For: крайний правый адрес
 * заголовка дописывает сам прокси, всё левее мог подделать клиент.
 */
final class ClientAddressResolver {

    private static final String FORWARDED_FOR = "X-Forwarded-For";

    private final List<IpAddressMatcher> trustedProxies;

    ClientAddressResolver(List<String> trustedProxies) {
        this.trustedProxies = trustedProxies == null ? List.of() : trustedProxies.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(ClientAddressResolver::matcher)
                .toList();
    }

    String resolve(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        if (peer == null || trustedProxies.isEmpty()) {
            return peer;
        }
        try {
            if (trustedProxies.stream().noneMatch(proxy -> proxy.matches(peer))) {
                return peer;
            }
        } catch (RuntimeException notAnAddress) {
            return peer;
        }
        String forwarded = request.getHeader(FORWARDED_FOR);
        if (forwarded == null) {
            return peer;
        }
        String candidate = forwarded.substring(forwarded.lastIndexOf(',') + 1).strip();
        return IpLiterals.isIpLiteral(candidate) ? candidate : peer;
    }

    private static IpAddressMatcher matcher(String value) {
        String entry = value.strip();
        int slash = entry.indexOf('/');
        String address = slash < 0 ? entry : entry.substring(0, slash);
        String mask = slash < 0 ? null : entry.substring(slash + 1);
        boolean valid = IpLiterals.isIpLiteral(address)
                && (mask == null || (mask.length() <= 3 && IpLiterals.isAsciiDigits(mask)));
        if (!valid) {
            throw invalid(entry, null);
        }
        try {
            return new IpAddressMatcher(entry);
        } catch (RuntimeException maskOutOfRange) {
            throw invalid(entry, maskOutOfRange);
        }
    }

    private static IllegalArgumentException invalid(String entry, RuntimeException cause) {
        return new IllegalArgumentException(
                "audit.user-activity.trusted-proxies: некорректный адрес или CIDR \"" + entry + "\"", cause);
    }
}
