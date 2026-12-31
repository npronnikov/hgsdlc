package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.util.matcher.DispatcherTypeRequestMatcher;
import jakarta.servlet.Filter;
import ru.hgd.sdlc.adapters.http.auth.ApiKeyAuthFilter;
import ru.hgd.sdlc.adapters.http.auth.AuthenticationEvents;
import ru.hgd.sdlc.adapters.http.auth.JsonAuthErrorHandler;
import ru.hgd.sdlc.adapters.http.auth.SecurityChainExtension;
import ru.hgd.sdlc.adapters.http.auth.JwtAuthFilter;
import ru.hgd.sdlc.adapters.http.auth.TokenAuthFilter;
import ru.hgd.sdlc.application.auth.AuthBootstrapProperties;
import ru.hgd.sdlc.application.auth.AuthProperties;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
import ru.hgd.sdlc.adapters.internal.worker.WorkerOwnerReadFilter;
import ru.hgd.sdlc.adapters.internal.worker.WorkerOwnerReadProof;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.domain.auth.User;

@Configuration("securityConfig")
@EnableMethodSecurity
@EnableConfigurationProperties({AuthProperties.class, AuthBootstrapProperties.class})
public class SecurityConfig {
    /**
     * Цепочка безопасности одинакова во всех ролях. Журнал действий в неё не входит: фильтры и обработчики
     * сообщают об увиденном через общий порт {@link AuthenticationEvents}, а слушает его только сборка
     * журнала (роль API). В роли без журнала слушателя нет — всё собирается с null, ничего не записывая.
     */
    @Bean
    public TokenAuthFilter tokenAuthFilter(ObjectProvider<AuthQueryUseCase> authQueryUseCase, Environment environment,
            ObjectProvider<WorkerSessionQuery> workerSessions, ObjectProvider<AuthenticationEvents> events,
            ObjectProvider<JwtAuthFilter> providerLogin) {
        if (ApplicationRole.read(environment) == ApplicationRole.WORKER
                && environment.getProperty("hgsdlc.worker.operator-recovery-enabled", Boolean.class, false)) {
            return new TokenAuthFilter(workerSessions.getObject()::authenticate);
        }
        // с фильтром токена внешнего провайдера JWT-подобный носитель разбирает он, без него — фильтр сессий
        // записывает такой носитель отвергнутым
        return new TokenAuthFilter(authQueryUseCase.getObject(), events.getIfAvailable(),
                providerLogin.getIfAvailable() != null);
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "hgsdlc.application.role",
            havingValue = "worker")
    public WorkerOwnerReadProof workerOwnerReadProof(Environment environment, WorkerSessionQuery sessions,
                                                      AuthorizationViews access) {
        return new WorkerOwnerReadProof(environment.getProperty("runtime.external-gate.secret-store-encryption-key"),
                sessions, access);
    }

    @Bean
    public ApiKeyAuthFilter apiKeyAuthFilter(ApiKeyQueryUseCase apiKeyQueryUseCase,
                                             ObjectProvider<AuthenticationEvents> events) {
        return new ApiKeyAuthFilter(apiKeyQueryUseCase, events.getIfAvailable());
    }

    @Bean
    public JsonAuthErrorHandler jsonAuthErrorHandler(ObjectMapper objectMapper,
                                                      ObjectProvider<AuthenticationEvents> events) {
        return new JsonAuthErrorHandler(objectMapper, events.getIfAvailable());
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   TokenAuthFilter tokenAuthFilter,
                                                   ApiKeyAuthFilter apiKeyAuthFilter,
                                                   // расширения роли за аутентифицирующими фильтрами (у журнала
                                                   // действий — свои): цепочка не знает ни их типов, ни имён
                                                   ObjectProvider<SecurityChainExtension> extensions,
                                                   ObjectProvider<JwtAuthFilter> jwtAuthFilterProvider,
                                                   ObjectProvider<WorkerOwnerReadProof> ownerRead,
                                                   JsonAuthErrorHandler jsonAuthErrorHandler) throws Exception {
        // Бин появляется только при настроенном auth.oidc.jwk-set-uri (OidcAuthConfig):
        // без OIDC цепочка остаётся прежней — ApiKey + opaque-сессии.
        JwtAuthFilter jwtAuthFilter = jwtAuthFilterProvider.getIfAvailable();
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // ASYNC-диспетчеризация — только серверная (Tomcat прогоняет завершение/
                        // обрыв async-запроса через цепочку ещё раз), поэтому авторизуем запрос
                        // один раз — на исходном REQUEST-dispatch. На повторном прогоне стримы
                        // (SSE/NDJSON) живут дольше сессии токена: logout/TTL истекает, контекст
                        // пустеет, ответ уже закоммичен — и ExceptionTranslationFilter роняет
                        // «Unable to handle the Spring Security Exception because the response
                        // is already committed» с ERROR-стектрейсом в лог.
                        .requestMatchers(new DispatcherTypeRequestMatcher(DispatcherType.ASYNC)).permitAll()
                        .requestMatchers("/", "/index.html", "/assets/**", "/favicon.ico", "/favicon.svg", "/manifest.webmanifest").permitAll()
                        .requestMatchers("/api/auth/login").permitAll()
                        // Публичный конфиг способов входа (local/oidc capability-флаги):
                        // фронтенд строит по нему экран логина до всякой аутентификации
                        .requestMatchers("/api/auth/config").permitAll()
                        // Callback внешних гейтов: публичный вход, авторизация —
                        // bearer-токен адаптера (constant-time сравнение hash в сервисе)
                        .requestMatchers("/api/external-gates/callback/**").permitAll()
                        .requestMatchers(JsonAuthErrorHandler.H2_CONSOLE_PATH + "**",
                                JsonAuthErrorHandler.SCHEDULER_PATH + "**").denyAll()
                        .requestMatchers("/actuator/health", "/actuator/health/liveness",
                                "/actuator/health/readiness").permitAll()
                        // Страница ошибок Boot: ERROR-dispatch после sendError() из любого места
                        // (в т.ч. рендер error page при обрыве async/SSE-запроса) проходит
                        // security-цепочку заново. Без permitAll её отбивал anyRequest()
                        // с пустым SecurityContext → AccessDeniedException в логах Tomcat.
                        .requestMatchers("/error").permitAll()
                        .requestMatchers(JsonAuthErrorHandler.EXTERNAL_API_PATH + "**").hasRole("API_KEY")
                        .requestMatchers(JsonAuthErrorHandler.ANALYTICS_PATH + "**")
                        .access((authentication, context) -> new AuthorizationDecision(
                                authentication.get().getPrincipal() instanceof User user
                                        && IdentityAuthorization.canViewAnalytics(user)))
                        .anyRequest().access((authentication, context) -> {
                            var current = authentication.get();
                            return new AuthorizationDecision(current.isAuthenticated()
                                    && !(current instanceof AnonymousAuthenticationToken)
                                    && !(current.getPrincipal() instanceof ApiKeyPrincipal));
                        })
                )
                .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(jsonAuthErrorHandler)
                        .accessDeniedHandler(jsonAuthErrorHandler))
                // Bearer-фильтры разбирают схему по форме credential: JwtAuthFilter —
                // только JWT (2 точки), TokenAuthFilter — только opaque-сессии (UUID).
                // Порядок ApiKey → JWT → opaque обязателен: TokenAuthFilter начинается
                // с clearContext() и должен пропускать JWT-shaped Bearer до затирания
                // контекста, установленного JwtAuthFilter.
                .addFilterBefore(tokenAuthFilter, UsernamePasswordAuthenticationFilter.class);

        // За всеми аутентифицирующими фильтрами — расширения роли, в том порядке, в каком их перечислили.
        // У журнала действий это аудитор (ему открыты только журнал и вход) и доступ к потоку журнала
        // приложения; отказ неоператору пишется следом — с кодом ответа, который получит клиент.
        // В роли worker расширений нет: события аутентификации и отказы по внутренним маршрутам журнал
        // не пишет — принято. Расширение попадает в цепочку целиком: одного фильтра без другого не бывает.
        Class<? extends Filter> after = UsernamePasswordAuthenticationFilter.class;
        for (Filter filter : extensions.orderedStream()
                .flatMap(extension -> extension.afterAuthentication().stream()).toList()) {
            http.addFilterAfter(filter, after);
            after = filter.getClass();
        }

        if (jwtAuthFilter != null) {
            http.addFilterBefore(jwtAuthFilter, TokenAuthFilter.class)
                .addFilterBefore(apiKeyAuthFilter, JwtAuthFilter.class);
        } else {
            http.addFilterBefore(apiKeyAuthFilter, UsernamePasswordAuthenticationFilter.class);
        }

        ownerRead.ifAvailable(proof -> http.addFilterBefore(new WorkerOwnerReadFilter(proof), ApiKeyAuthFilter.class));
        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration) throws Exception {
        return configuration.getAuthenticationManager();
    }
}
