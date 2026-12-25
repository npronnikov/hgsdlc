package ru.hgd.sdlc.adapters.http.auth;

import ru.hgd.sdlc.application.useractivity.service.JournalFingerprint;

import java.util.regex.Pattern;

/**
 * Отпечатки вместо значений в событиях аутентификации. Предъявленный ключ, токен сессии и токен
 * провайдера — секреты: в журнал они не попадают ни целиком, ни обрывком. Отпечаток — начало HMAC
 * с ключом процесса ({@link JournalFingerprint}) — не восстанавливает значение и не подбирается
 * по записи словарём (в поле ключа бывает и пароль), но отличает одно значение от другого и узнаёт
 * его снова: по нему видно, что сто попыток шли одним и тем же ключом.
 */
public final class CredentialFingerprint {

    /** Отпечаток предъявленного ключа и агента клиента. */
    static final int KEY_HEX = 12;
    /** Отпечаток токена: им же обозначается сессия входа по токену внешнего провайдера. */
    static final int TOKEN_HEX = 16;

    private static final String KEY_PURPOSE = "credential.key";
    private static final String TOKEN_PURPOSE = "credential.token";
    /** Назначение отделяет отпечаток субъекта от отпечатка токена: одно значение под другим назначением даёт другой отпечаток. */
    private static final String SUBJECT_PURPOSE = "oidc.subject";
    private static final String AGENT_PURPOSE = "credential.agent";

    private static final JournalFingerprint fingerprints = JournalFingerprint.processLocal();

    private static final Pattern UUID_SEGMENT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern NUMBER_SEGMENT = Pattern.compile("\\d+");

    private CredentialFingerprint() {
    }

    public static String key(String value) {
        return fingerprints.hex(KEY_PURPOSE, value, KEY_HEX);
    }

    public static String token(String value) {
        return fingerprints.hex(TOKEN_PURPOSE, value, TOKEN_HEX);
    }

    /** Отпечаток субъекта внешней личности: провайдер строит его из личных данных, в журнале остаётся только он. */
    public static String subject(String value) {
        return fingerprints.hex(SUBJECT_PURPOSE, value, TOKEN_HEX);
    }

    /** Агент клиента для ключа слияния: сам агент бывает длинным и вводит его клиент — в ключе достаточно отличать клиентов. */
    public static String agent(String userAgent) {
        return userAgent == null || userAgent.isBlank() ? "-" : fingerprints.hex(AGENT_PURPOSE, userAgent, KEY_HEX);
    }

    /**
     * Форма маршрута по пути запроса: фильтры аутентификации идут до подбора обработчика, и шаблон
     * маршрута им неизвестен. Идентификаторы в пути заменяются на {@code {id}} — опрос одного и того же
     * ресурса и того же вида ресурсов сливается, разные разделы остаются разными ключами.
     */
    static String routeShape(String path) {
        if (path == null || path.isBlank()) {
            return "/";
        }
        String[] segments = path.split("/", -1);
        StringBuilder shape = new StringBuilder(path.length());
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                shape.append('/');
            }
            String segment = segments[i];
            if (!segment.isEmpty() && (UUID_SEGMENT.matcher(segment).matches() || NUMBER_SEGMENT.matcher(segment).matches())) {
                shape.append("{id}");
            } else {
                shape.append(segment);
            }
        }
        return shape.toString();
    }
}
