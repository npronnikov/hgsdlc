package ru.hgd.sdlc.application.publication.port.out;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpConnectTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Locale;

public final class ScmApiClientHelper {

    public static final ObjectMapper JSON = new ObjectMapper();
    /** Начало текста, в который клиенты заворачивают и отказ хранилища, и сбой транспорта. */
    public static final String PR_CREATION_FAILED = "PR creation failed: ";

    public static String normalizeScmProvider(String rawProvider, String defaultProvider, List<String> supportedProviders) {
        String normalizedDefaultProvider = defaultProvider == null ? "" : defaultProvider.trim().toLowerCase(Locale.ROOT);
        if (rawProvider == null || rawProvider.isBlank()) {
            return normalizedDefaultProvider;
        }
        String normalized = rawProvider.trim().toLowerCase(Locale.ROOT).replace(' ', '-').replace('_', '-');
        if (!supportedProviders.contains(normalized)) {
            throw new ValidationException("scm_provider must be " + String.join(", ", supportedProviders));
        }
        return normalized;
    }

    public static String normalizeScmApiBaseUrl(String provider, String rawBaseUrl, String defaultApiBaseUrl) {
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            return defaultApiBaseUrl == null ? "" : defaultApiBaseUrl;
        }
        String normalized = rawBaseUrl.trim();
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            throw new ValidationException("scm_api_base_url must start with http:// or https://");
        }
        return normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
    }

    /**
     * Текст сбоя транспорта при создании merge request. У отказа соединения и у прерывания JDK не пишет
     * своего сообщения: берётся первое сообщение по цепочке причин, иначе сбой назван по виду исключения.
     */
    public static String transportFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null && !cause.getMessage().isBlank()) {
                return cause.getMessage();
            }
        }
        if (failure instanceof ConnectException) {
            return "connection to the SCM API refused or host unreachable";
        }
        if (failure instanceof HttpConnectTimeoutException) {
            return "connection to the SCM API timed out";
        }
        return failure.getClass().getSimpleName();
    }

    public static RepoCoordinates parseRepoCoordinates(String repoUrl) {
        if (repoUrl == null || repoUrl.isBlank()) {
            throw new ValidationException("catalog_repo_url is required");
        }
        String trimmed = repoUrl.trim();
        String path;
        if (trimmed.startsWith("git@")) {
            int separatorIndex = trimmed.indexOf(':');
            if (separatorIndex < 0 || separatorIndex + 1 >= trimmed.length()) {
                throw new ValidationException("Repository URL must include owner/repo: " + repoUrl);
            }
            path = trimmed.substring(separatorIndex + 1);
        } else {
            try {
                URI parsed = URI.create(trimmed);
                path = parsed.getPath();
                if (path == null) {
                    throw new ValidationException("Repository URL must include owner/repo: " + repoUrl);
                }
                if (path.startsWith("/")) {
                    path = path.substring(1);
                }
            } catch (IllegalArgumentException ex) {
                throw new ValidationException("Invalid repository URL: " + repoUrl);
            }
        }
        if (path.endsWith(".git")) {
            path = path.substring(0, path.length() - 4);
        }
        String[] parts = path.split("/");
        if (parts.length > 2 && "scm".equalsIgnoreCase(parts[0])) {
            String[] repoParts = new String[parts.length - 1];
            System.arraycopy(parts, 1, repoParts, 0, repoParts.length);
            parts = repoParts;
        }
        if (parts.length < 2) {
            throw new ValidationException("Repository URL must include owner/repo: " + repoUrl);
        }
        return new RepoCoordinates(parts[0], parts[1]);
    }

    public static PrResult parsePrResult(String body) throws IOException {
        Map<?, ?> parsed = JSON.readValue(body, Map.class);
        Object prUrl = parsed.get("html_url");
        if (prUrl == null) {
            prUrl = parsed.get("url");
        }
        Object number = parsed.get("number");
        return new PrResult(prUrl == null ? null : String.valueOf(prUrl), number instanceof Number n ? n.intValue() : null);
    }

    public static Object extractFirstLinkHref(Object raw) {
        if (raw instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> first) {
            Object href = first.get("href");
            if (href != null) {
                return href;
            }
        }
        if (raw instanceof Map<?, ?> map) {
            Object href = map.get("href");
            if (href != null) {
                return href;
            }
        }
        return null;
    }

    public static String authUser(String gitUsername) {
        if (gitUsername == null || gitUsername.isBlank()) {
            return "x-access-token";
        }
        return gitUsername.trim();
    }

    public static String branchRef(String branchName) {
        String normalized = branchName == null ? "" : branchName.trim();
        if (normalized.startsWith("refs/heads/")) {
            return normalized;
        }
        return "refs/heads/" + normalized;
    }

    public static String encodeBasicAuth(String username, String token) {
        return java.util.Base64.getEncoder().encodeToString((username + ":" + token).getBytes(StandardCharsets.UTF_8));
    }

    public static boolean samePullRequestRepository(Object sourceRef, Object targetRef,
                                                    String repositoryField, String identityField) {
        if (sourceRef instanceof Map<?, ?> source && targetRef instanceof Map<?, ?> target
                && source.get(repositoryField) instanceof Map<?, ?> sourceRepo
                && target.get(repositoryField) instanceof Map<?, ?> targetRepo) {
            String id = stringValue(sourceRepo.get(identityField));
            return !id.isBlank() && id.equals(stringValue(targetRepo.get(identityField)));
        }
        return false;
    }

    public static String nestedStringValue(Map<?, ?> fields, String... path) {
        Object value = fields;
        for (String key : path) {
            if (!(value instanceof Map<?, ?> map)) {
                return null;
            }
            value = map.get(key);
        }
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    public static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    public static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
