package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.auth.oidc.OidcLoginJournal;
import ru.hgd.sdlc.domain.auth.User;

/**
 * Порт входа через внешнего провайдера для фильтра токенов общей сборки ролей — поверх контракта
 * журнала: фильтр не знает журнала и типа пользователя, журнал получает и то и другое, а контекст
 * запроса собирается здесь с настоящим кодом ответа.
 */
public final class ProviderLoginJournalAdapter implements ProviderLoginJournal {

    private final OidcLoginJournal loginJournal;
    private final ServletRequestContextAdapter contextAdapter;

    public ProviderLoginJournalAdapter(OidcLoginJournal loginJournal, ServletRequestContextAdapter contextAdapter) {
        this.loginJournal = loginJournal;
        this.contextAdapter = contextAdapter;
    }

    @Override
    public boolean firstRequest(Jwt jwt) {
        return loginJournal.firstRequest(jwt);
    }

    @Override
    public void loggedIn(Object user, Jwt jwt, boolean roleFromToken, HttpServletRequest request, int status) {
        if (!(user instanceof User entered)) {
            return;
        }
        loginJournal.loggedIn(entered, jwt, roleFromToken, contextAdapter.of(request, status));
    }
}
