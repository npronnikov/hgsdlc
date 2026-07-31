package ru.hgd.sdlc.application.execution.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Component
@ConfigurationProperties(prefix = "runtime")
public class RuntimeRetryProperties {
    private List<String> retryableNodeErrorCodes = List.of();

    public List<String> getRetryableNodeErrorCodes() {
        return compact(retryableNodeErrorCodes).stream().toList();
    }

    public void setRetryableNodeErrorCodes(List<String> retryableNodeErrorCodes) {
        this.retryableNodeErrorCodes = retryableNodeErrorCodes == null ? List.of() : retryableNodeErrorCodes;
    }

    public Set<String> retryableNodeErrorCodeSet() {
        return normalize(retryableNodeErrorCodes);
    }

    private LinkedHashSet<String> compact(List<String> values) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (values == null) {
            return result;
        }
        for (String value : values) {
            String trimmed = TextUtil.trimToNull(value);
            if (trimmed != null) {
                result.add(trimmed);
            }
        }
        return result;
    }

    private LinkedHashSet<String> normalize(List<String> values) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (values == null) {
            return result;
        }
        for (String value : values) {
            String normalized = TextUtil.normalize(TextUtil.trimToNull(value));
            if (!normalized.isBlank()) {
                result.add(normalized);
            }
        }
        return result;
    }
}
