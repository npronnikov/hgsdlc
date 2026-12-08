package ru.hgd.sdlc.bootstrap;

import org.springframework.core.env.Environment;

import java.util.Locale;

enum ApplicationRole {
    STANDALONE,
    API,
    WORKER;

    private static final String PROPERTY = "hgsdlc.application.role";

    static ApplicationRole read(Environment environment) {
        String value = environment.getProperty(PROPERTY, "standalone");
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(PROPERTY + " must be one of standalone, api, worker", ex);
        }
    }
}
