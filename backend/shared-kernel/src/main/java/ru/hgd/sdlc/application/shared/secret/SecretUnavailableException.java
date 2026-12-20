package ru.hgd.sdlc.application.shared.secret;

/** The referenced secret cannot be resolved. Messages never contain its value. */
public class SecretUnavailableException extends IllegalStateException {
    public SecretUnavailableException(String message) {
        super(message);
    }
}
