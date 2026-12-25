package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.auth.oidc.OidcLoginJournal;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.domain.auth.User;

/**
 * Порт входа через внешнего провайдера для фильтра токенов общей сборки ролей — поверх контракта
 * журнала: фильтр не знает журнала и типа пользователя, журнал получает и то и другое, а контекст
 * запроса собирается здесь с настоящим кодом ответа. Откуда взята роль входа — из клеймов токена или
 * из базы — журнал узнаёт у распознавателя токена сам.
 */
public final class ProviderLoginJournalAdapter implements ProviderLoginJournal {

    private final OidcLoginJournal loginJournal;
    private final ServletRequestContextAdapter contextAdapter;
    /** null — распознавателя токенов в этом контексте нет: у входа считается роль из базы. */
    private final OidcUserResolver userResolver;

    public ProviderLoginJournalAdapter(OidcLoginJournal loginJournal, ServletRequestContextAdapter contextAdapter,
                                       OidcUserResolver userResolver) {
        this.loginJournal = loginJournal;
        this.contextAdapter = contextAdapter;
        this.userResolver = userResolver;
    }

    @Override
    public boolean firstRequest(Jwt jwt) {
        return loginJournal.firstRequest(jwt);
    }

    @Override
    public void loggedIn(Object user, Jwt jwt, HttpServletRequest request, int status) {
        if (!(user instanceof User entered)) {
            return;
        }
        boolean roleFromToken = userResolver != null && userResolver.roleFromToken(jwt);
        loginJournal.loggedIn(entered, jwt, roleFromToken, contextAdapter.of(request, status));
    }
}
