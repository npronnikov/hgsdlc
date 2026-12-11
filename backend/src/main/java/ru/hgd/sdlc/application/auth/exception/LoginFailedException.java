package ru.hgd.sdlc.application.auth.exception;

/** Вход по паролю не удался; журнал действий пишет причину, когда транзакция входа уже закончилась. */
public class LoginFailedException extends AuthException {

    private final String username;
    private final String reason;

    public LoginFailedException(String message, String username, String reason) {
        super(message);
        this.username = username;
        this.reason = reason;
    }

    public String username() {
        return username;
    }

    public String reason() {
        return reason;
    }
}
