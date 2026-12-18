package ru.hgd.sdlc.application.analytics;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Component
@ConfigurationProperties(prefix = "runtime")
public class AnalyticsErrorProperties {
    private Set<String> humanErrorCodes = Set.of();
    private Set<String> applicationErrorCodes = Set.of();

    public Set<String> getHumanErrorCodes() { return humanErrorCodes; }
    public Set<String> getApplicationErrorCodes() { return applicationErrorCodes; }

    public void setHumanErrorCodes(Set<String> codes) { humanErrorCodes = normalize(codes); }
    public void setApplicationErrorCodes(Set<String> codes) { applicationErrorCodes = normalize(codes); }

    @PostConstruct
    public void validate() {
        Set<String> overlap = new HashSet<>(humanErrorCodes);
        overlap.retainAll(applicationErrorCodes);
        if (!overlap.isEmpty()) {
            throw new IllegalStateException("runtime human_error_codes and application_error_codes overlap: " + overlap);
        }
    }

    public static String normalizeCode(String code) {
        return code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
    }

    private Set<String> normalize(Set<String> codes) {
        return codes == null ? Set.of() : codes.stream().map(AnalyticsErrorProperties::normalizeCode)
                .filter(code -> !code.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }
}
