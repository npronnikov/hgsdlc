package ru.hgd.sdlc.application.auth.exception;

/**
 * Аккаунт отключён после выпуска токена: stateless JWT нечем отозвать, поэтому
 * признак проверяется на каждом OIDC-входе (аналогично парольному логину).
 */
public class AccountDisabledException extends AuthException {
    public AccountDisabledException(String message) {
        super(message);
    }
}
