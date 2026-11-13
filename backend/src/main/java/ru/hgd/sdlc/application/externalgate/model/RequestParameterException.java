package ru.hgd.sdlc.application.externalgate.model;

import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;

/** Intentionally excludes source templates, rendered values and exception causes. */
public class RequestParameterException extends ValidationException {
    private final String code;
    private final String location;

    public RequestParameterException(String code, String location) {
        super(code + ": " + location, List.of(code + ": " + location));
        this.code = code;
        this.location = location;
    }

    public String code() { return code; }

    public RequestParameterException at(String context) {
        return new RequestParameterException(code, context + ": " + location);
    }
}
