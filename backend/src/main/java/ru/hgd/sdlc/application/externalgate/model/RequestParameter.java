package ru.hgd.sdlc.application.externalgate.model;

/** A configured value is a template; a resolved value is ready for transport encoding. */
public record RequestParameter(String name, String value, Location in) {
    public enum Location { BODY, HEADER, QUERY }
}
