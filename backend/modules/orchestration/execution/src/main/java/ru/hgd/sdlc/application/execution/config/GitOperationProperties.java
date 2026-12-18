package ru.hgd.sdlc.application.execution.config;

import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "runtime.git")
@Getter
public class GitOperationProperties {

    private int timeoutSeconds = 900;

    public void setTimeoutSeconds(int timeoutSeconds) {
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("runtime.git.timeout-seconds must be greater than zero");
        }
        this.timeoutSeconds = timeoutSeconds;
    }
}
