package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authorization.AuthorizationDecision;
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
import org.springframework.beans.factory.annotation.Qualifier;
import ru.hgd.sdlc.adapters.http.auth.AccessDeniedJournal;
import ru.hgd.sdlc.adapters.http.auth.ApiKeyAuthFilter;
import ru.hgd.sdlc.adapters.http.auth.AuthEventJournal;
import ru.hgd.sdlc.adapters.http.auth.JsonAuthErrorHandler;
import ru.hgd.sdlc.adapters.http.auth.JwtAuthFilter;
import ru.hgd.sdlc.adapters.http.auth.TokenAuthFilter;
import ru.hgd.sdlc.application.auth.AuthBootstrapProperties;
import ru.hgd.sdlc.application.auth.AuthProperties;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.domain.auth.User;

@Configuration("securityConfig")
@EnableMethodSecurity
@EnableConfigurationProperties({AuthProperties.class, AuthBootstrapProperties.class})
public class SecurityConfig {
    /**
     * Цепочка безопасности одинакова во всех ролях. Журнал действий в неё не входит: фильтры и обработчики
     * пишут в него через порты {@link AuthEventJournal} и {@link AccessDeniedJournal}, а реализует их
     * только сборка журнала (роль API). В роли без журнала бинов нет — всё собирается с null, ничего не записывая.
     */
    @Bean
    public TokenAuthFilter tokenAuthFilter(ObjectProvider<AuthQueryUseCase> authQueryUseCase, Environment environment,
            ObjectProvider<WorkerSessionQuery> workerSessions, ObjectProvider<AuthEventJournal> authJournal,
            ObjectProvider<JwtAuthFilter> providerLogin) {
        if (ApplicationRole.read(environment) == ApplicationRole.WORKER
                && environment.getProperty("hgsdlc.worker.operator-recovery-enabled", Boolean.class, false)) {
            return new TokenAuthFilter(workerSessions.getObject()::authenticate);
        }
        // с фильтром токена внешнего провайдера JWT-подобный носитель разбирает он, без него — фильтр сессий
        // записывает такой носитель отвергнутым
        return new TokenAuthFilter(authQueryUseCase.getObject(), authJournal.getIfAvailable(),
                providerLogin.getIfAvailable() != null);
    }

    @Bean
    public ApiKeyAuthFilter apiKeyAuthFilter(ApiKeyQueryUseCase apiKeyQueryUseCase,
                                             ObjectProvider<AuthEventJournal> authJournal) {
        return new ApiKeyAuthFilter(apiKeyQueryUseCase, authJournal.getIfAvailable());
    }

    @Bean
    public JsonAuthErrorHandler jsonAuthErrorHandler(ObjectMapper objectMapper,
                                                      ObjectProvider<AccessDeniedJournal> accessDeniedJournal,
                                                      ObjectProvider<AuthEventJournal> authJournal) {
        return new JsonAuthErrorHandler(objectMapper, accessDeniedJournal.getIfAvailable(),
                authJournal.getIfAvailable());
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   TokenAuthFilter tokenAuthFilter,
                                                   ApiKeyAuthFilter apiKeyAuthFilter,
                                                   // фильтры журнала действий (сборка журнала, только роль API):
                                                   // по имени, чтобы цепочка не знала их типов
                                                   @Qualifier("auditorScopeFilter") ObjectProvider<Filter> auditorScopeFilter,
                                                   @Qualifier("appLogStreamAccessFilter") ObjectProvider<Filter> appLogStreamAccessFilter,
                                                   ObjectProvider<JwtAuthFilter> jwtAuthFilterProvider,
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
                        .anyRequest().authenticated()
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

        // За всеми аутентифицирующими фильтрами: аудитору открыты только журнал и вход.
        // Отказ неоператору в журнале приложения пишется следом — с кодом ответа, который получит клиент.
        // Без журнала (роль worker) обоих фильтров в цепочке нет: события аутентификации и отказов
        // по внутренним маршрутам журнал не пишет — принято.
        Filter auditorScope = auditorScopeFilter.getIfAvailable();
        Filter appLogStreamAccess = appLogStreamAccessFilter.getIfAvailable();
        if (auditorScope != null && appLogStreamAccess != null) {
            http.addFilterAfter(auditorScope, UsernamePasswordAuthenticationFilter.class)
                    .addFilterAfter(appLogStreamAccess, auditorScope.getClass());
        }

        if (jwtAuthFilter != null) {
            http.addFilterBefore(jwtAuthFilter, TokenAuthFilter.class)
                .addFilterBefore(apiKeyAuthFilter, JwtAuthFilter.class);
        } else {
            http.addFilterBefore(apiKeyAuthFilter, UsernamePasswordAuthenticationFilter.class);
        }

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
