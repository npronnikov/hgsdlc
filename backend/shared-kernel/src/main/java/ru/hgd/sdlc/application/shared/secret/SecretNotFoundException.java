package ru.hgd.sdlc.application.shared.secret;

/** The reference is valid but no matching secret exists. */
public class SecretNotFoundException extends SecretUnavailableException {
    public SecretNotFoundException(String message) {
        super(message);
    }
}
