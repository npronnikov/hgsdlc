package ru.hgd.sdlc.adapters.http.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.web.util.matcher.IpAddressMatcher;

import java.util.List;
import java.util.regex.Pattern;

/**
 * IP пользователя для журнала действий. Адрес берётся из соединения с бэкендом, а для
 * запроса от доверенного обратного прокси — из X-Forwarded-For: крайний правый адрес
 * заголовка дописывает сам прокси, всё левее мог подделать клиент. Заголовкам доверенного
 * прокси доверяем и в остальном: его X-Request-Id журнал хранит как идентификатор запроса
 * на прокси ({@code details.upstream_request_id}); идентификатором самого события он не становится.
 */
public final class ClientAddressResolver {

    private static final Logger log = LoggerFactory.getLogger(ClientAddressResolver.class);
    private static final String FORWARDED_FOR = "X-Forwarded-For";
    /** Идентификатор запроса на прокси: печатные знаки без пробелов и разделителей, иначе в событии его нет. */
    static final String UPSTREAM_REQUEST_ID_HEADER = "X-Request-Id";
    private static final Pattern UPSTREAM_REQUEST_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private final List<IpAddressMatcher> trustedProxies;

    ClientAddressResolver(List<String> trustedProxies) {
        this.trustedProxies = trustedProxies == null ? List.of() : trustedProxies.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(ClientAddressResolver::matcher)
                .toList();
    }

    String resolve(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        if (peer == null || !isTrustedProxy(request)) {
            return peer;
        }
        String forwarded = request.getHeader(FORWARDED_FOR);
        if (forwarded == null) {
            return peer;
        }
        String candidate = forwarded.substring(forwarded.lastIndexOf(',') + 1).strip();
        return IpLiterals.isIpLiteral(candidate) ? candidate : peer;
    }

    /** Запрос пришёл от доверенного обратного прокси: его заголовки описывают клиента, а не его самого. */
    boolean isTrustedProxy(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        if (peer == null || trustedProxies.isEmpty()) {
            return false;
        }
        try {
            return trustedProxies.stream().anyMatch(proxy -> proxy.matches(peer));
        } catch (RuntimeException notAnAddress) {
            return false;
        }
    }

    /**
     * Идентификатор, присланный доверенным прокси в {@code X-Request-Id}; null — прокси не доверенный,
     * заголовка нет или в нём что-то кроме идентификатора. От прочих адресов заголовок не читается:
     * его может подделать сам клиент.
     */
    String upstreamRequestId(HttpServletRequest request) {
        return isTrustedProxy(request) ? upstreamRequestId(request.getHeader(UPSTREAM_REQUEST_ID_HEADER)) : null;
    }

    static String upstreamRequestId(String header) {
        if (header == null) {
            return null;
        }
        String candidate = header.strip();
        return UPSTREAM_REQUEST_ID.matcher(candidate).matches() ? candidate : null;
    }

    /**
     * С профилем {@code prod} и пустым списком доверенных прокси адрес клиента в журнале — адрес прокси,
     * а за ним адресов не видно. Запуск не прерывается, но в журнал приложения пишется одно предупреждение.
     */
    public static void warnIfNoTrustedProxy(Environment environment, List<String> trustedProxies) {
        boolean empty = trustedProxies == null || trustedProxies.stream().noneMatch(value -> value != null && !value.isBlank());
        if (empty && environment.acceptsProfiles(Profiles.of("prod"))) {
            log.warn("user_activity_trusted_proxies_empty profile=prod "
                    + "hint=behind a reverse proxy the activity journal records the proxy address instead of the "
                    + "client address; set USER_AUDIT_TRUSTED_PROXIES to the proxy addresses or CIDRs");
        }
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
                "user-audit.trusted-proxies: некорректный адрес или CIDR \"" + entry + "\"", cause);
    }
}
