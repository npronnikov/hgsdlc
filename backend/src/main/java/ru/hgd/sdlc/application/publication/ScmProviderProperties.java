package ru.hgd.sdlc.application.publication;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import lombok.Getter;
import lombok.Setter;
import ru.hgd.sdlc.domain.shared.ValidationException;

@Component
@ConfigurationProperties(prefix = "scm")
@Getter
@Setter
public class ScmProviderProperties {

    private Map<String, Provider> providers = new LinkedHashMap<>();

    public Provider requireProvider(String provider) {
        String normalized = provider == null ? "" : provider.trim().toLowerCase(java.util.Locale.ROOT);
        Provider config = providers.get(normalized);
        if (config == null) {
            throw new ValidationException("Unknown SCM provider configuration: " + normalized);
        }
        return config;
    }

    @Getter
    @Setter
    public static class Provider {
        private boolean defaultProvider;
        private String defaultApiBaseUrl = "";
        private String uiPrPath = "";
        private String apiPrPath = "";

        public Pattern uiPrPathPattern() {
            if (uiPrPath == null || uiPrPath.isBlank()) {
                throw new ValidationException("ui_pr_path is required");
            }
            return Pattern.compile(uiPrPath);
        }

        public Pattern apiPrPathPattern() {
            if (apiPrPath == null || apiPrPath.isBlank()) {
                throw new ValidationException("api_pr_path is required");
            }
            return Pattern.compile(apiPrPath);
        }
    }
}
