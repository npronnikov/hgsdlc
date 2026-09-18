package ru.hgd.sdlc.application.publication;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** GitLab REST transport. Server-provided URLs may never expand the credential's scope. */
final class GitlabHttpClient {
    private static final int MAX_REDIRECTS = 5;
    private static final Pattern LINK = Pattern.compile("<([^>]+)>([^<>]*)");
    private static final Pattern REL = Pattern.compile("(?:^|;)\\s*rel\\s*=\\s*(?:\"([^\"]*)\"|([^\\s;,]+))", Pattern.CASE_INSENSITIVE);

    private final URI apiBase;
    private final String apiPath;
    private final String token;
    private final Duration timeout;

    GitlabHttpClient(String apiBaseUrl, String token, Duration timeout) {
        this.apiBase = URI.create(apiBaseUrl.replaceAll("/+$", ""));
        this.apiPath = apiBase.getPath() + "/";
        this.token = token;
        this.timeout = timeout;
    }

    Response get(String url) throws IOException, InterruptedException {
        return send(URI.create(url), "GET", null);
    }

    Response post(String url, String body) throws IOException, InterruptedException {
        return send(URI.create(url), "POST", body);
    }

    private Response send(URI uri, String method, String body) throws IOException, InterruptedException {
        Set<URI> visited = new HashSet<>();
        HttpClient http = HttpClient.newHttpClient();
        for (int redirects = 0; ; redirects++) {
            validate(uri);
            if (!visited.add(uri) || redirects > MAX_REDIRECTS) {
                throw new IOException("GitLab redirect limit or loop detected");
            }
            HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(timeout)
                    .header("Accept", "application/json");
            if (token != null && !token.isBlank()) {
                request.header("PRIVATE-TOKEN", token);
            }
            if ("POST".equals(method)) {
                request.header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body));
            } else {
                request.GET();
            }
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) {
                return new Response(uri, status, response.body(), response.headers());
            }
            String location = response.headers().firstValue("Location")
                    .orElseThrow(() -> new IOException("GitLab redirect has no Location header"));
            uri = resolve(uri, location);
            if (status == 303) {
                method = "GET";
                body = null;
            }
        }
    }

    String nextPage(Response response) throws IOException {
        for (String header : response.headers().allValues("Link")) {
            Matcher links = LINK.matcher(header);
            while (links.find()) {
                Matcher rel = REL.matcher(links.group(2));
                if (rel.find()) {
                    String relations = rel.group(1) == null ? rel.group(2) : rel.group(1);
                    for (String relation : relations.split("\\s+")) {
                        if ("next".equalsIgnoreCase(relation)) {
                            return resolve(response.uri(), links.group(1)).toString();
                        }
                    }
                }
            }
        }
        return null;
    }

    private URI resolve(URI current, String target) throws IOException {
        try {
            // URI.resolve treats a query-only reference as a sibling path on the JDK.
            URI resolved = target.startsWith("?")
                    ? URI.create(current.toString().split("\\?", 2)[0] + target)
                    : current.resolve(target);
            validate(resolved);
            return resolved;
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid GitLab navigation URL", ex);
        }
    }

    private void validate(URI uri) throws IOException {
        String path = uri.getPath();
        if (apiBase.getHost() == null || uri.getHost() == null
                || !apiBase.getScheme().equalsIgnoreCase(uri.getScheme())
                || !apiBase.getHost().equalsIgnoreCase(uri.getHost())
                || port(apiBase) != port(uri)
                || uri.getUserInfo() != null || uri.getFragment() != null
                || path == null || !path.startsWith(apiPath) || path.contains("\\")) {
            throw new IOException("GitLab navigation URL is outside the configured API");
        }
        for (String segment : path.split("/")) {
            if (".".equals(segment) || "..".equals(segment)) {
                throw new IOException("GitLab navigation URL contains path traversal");
            }
        }
    }

    private static int port(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
    }

    record Response(URI uri, int statusCode, String body, HttpHeaders headers) {
    }
}
