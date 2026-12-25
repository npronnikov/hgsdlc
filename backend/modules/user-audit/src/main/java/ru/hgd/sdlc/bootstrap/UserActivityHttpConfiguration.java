package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.adapters.http.ResponseFacts;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityResponseFacts;
import ru.hgd.sdlc.adapters.http.auth.AuthEventCoalescer;
import ru.hgd.sdlc.adapters.http.auth.AuthJournal;
import ru.hgd.sdlc.adapters.http.auth.CredentialFingerprint;
import ru.hgd.sdlc.adapters.http.auth.CredentialIdentifier;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.adapters.http.useractivity.ClientAddressResolver;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.adapters.http.auth.ProviderLoginJournal;
import ru.hgd.sdlc.adapters.http.auth.ProviderLoginJournalAdapter;
import ru.hgd.sdlc.application.auth.oidc.DefaultOidcLoginJournal;
import ru.hgd.sdlc.application.auth.oidc.OidcLoginJournal;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;

/**
 * Контекст запроса журнала действий и запись отказов в доступе: нужны цепочке безопасности в каждой роли.
 * Здесь же — события аутентификации (ключи API, отвергнутые учётные данные, запросы без входа, вход через
 * внешнего провайдера): одно на экземпляр слияние повторов для всех точек их записи.
 */
@Configuration(proxyBeanMethods = false)
@Import({ServletRequestContextAdapter.class, AccessDeniedRecorder.class})
public class UserActivityHttpConfiguration {

    /** Без рекордера журнала экземпляр ничего не пишет и ключей не запоминает. */
    @Bean
    public AuthEventCoalescer authEventCoalescer(ObjectProvider<UserActivityRecorder> recorder,
                                                 ObjectProvider<AuditUserActivityProperties> properties) {
        UserActivityRecorder journal = recorder.getIfAvailable();
        int windowSeconds = properties.getIfAvailable(AuditUserActivityProperties::new).getApiKeyCoalesceSeconds();
        return new AuthEventCoalescer(windowSeconds, journal == null ? null : journal::record);
    }

    /** Факты ответа для журнала: совет ответа общей сборки ролей оставляет их в запросе через этот порт. */
    @Bean
    public ResponseFacts responseFacts() {
        return new ResponseFacts() {
            @Override
            public void capture(jakarta.servlet.http.HttpServletRequest request, Object body) {
                ActivityResponseFacts.capture(request, body);
            }

            @Override
            public void captureError(jakarta.servlet.http.HttpServletRequest request, Object body) {
                // текст отказа из тела ответа журнал не хранит
            }
        };
    }

    /**
     * Единственный слушатель общего порта security-цепочки ({@code AuthenticationEvents}) — журнал:
     * отказы в доступе и вход по токену провайдера он передаёт своим же точкам записи.
     * Журнал не ведётся (урезанные security-конфигурации тестов): фильтры собираются, ничего не записывая.
     */
    @Bean
    public AuthJournal authJournal(ObjectProvider<UserActivityRecorder> recorder,
                                   ObjectProvider<ServletRequestContextAdapter> contextAdapter,
                                   AuthEventCoalescer coalescer,
                                   ObjectProvider<AccessDeniedRecorder> accessDenied,
                                   ObjectProvider<ProviderLoginJournal> providerLogin) {
        return new AuthJournal(recorder.getIfAvailable(), contextAdapter.getIfAvailable(), coalescer,
                accessDenied.getIfAvailable(), providerLogin.getIfAvailable());
    }

    /**
     * Журнал входа через внешнего провайдера: контракт оставлен в identity — по нему распознаватель токена
     * и JWT-фильтр пишут события, не зная журнала действий. Отпечатки токена и субъекта берутся у общего
     * держателя: вход и отказ одного токена узнаются по одному отпечатку внутри экземпляра.
     */
    @Bean
    public OidcLoginJournal oidcLoginJournal(UserActivityRecorder recorder) {
        return new DefaultOidcLoginJournal(recorder, CredentialFingerprint::token, CredentialFingerprint::subject);
    }

    /** Контракт входа через провайдера для слушателя общего порта цепочки: тот не знает журнала и типа пользователя. */
    @Bean
    public ProviderLoginJournal providerLoginJournal(OidcLoginJournal loginJournal, ServletRequestContextAdapter contextAdapter,
                                                     ObjectProvider<OidcUserResolver> userResolver) {
        return new ProviderLoginJournalAdapter(loginJournal, contextAdapter, userResolver.getIfAvailable());
    }

    /** Чей запрос отклонён: только актёр, установленный фильтрами этого же запроса; базу не читает. */
    @Bean
    public CredentialIdentifier credentialIdentifier() {
        return new CredentialIdentifier();
    }

    /**
     * С профилем {@code prod} и пустым списком доверенных прокси в журнале действий адрес прокси вместо
     * адреса клиента: одно предупреждение при старте, запуск не прерывается.
     */
    @Bean
    public SmartInitializingSingleton trustedProxyStartupWarning(Environment environment,
                                                                  ObjectProvider<AuditUserActivityProperties> properties) {
        return () -> ClientAddressResolver.warnIfNoTrustedProxy(environment,
                properties.getIfAvailable(AuditUserActivityProperties::new).getTrustedProxies());
    }
}
