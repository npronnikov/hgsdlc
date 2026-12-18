package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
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
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.http.auth.ApiKeyAuthFilter;
import ru.hgd.sdlc.adapters.http.auth.AuditorScopeFilter;
import ru.hgd.sdlc.adapters.http.auth.JsonAuthErrorHandler;
import ru.hgd.sdlc.adapters.http.auth.JwtAuthFilter;
import ru.hgd.sdlc.adapters.http.auth.TokenAuthFilter;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.adapters.http.useractivity.AppLogStreamAccessFilter;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.adapters.persistence.auth.WorkerSessionAuthenticator;
import ru.hgd.sdlc.application.auth.AuthBootstrapProperties;
import ru.hgd.sdlc.application.auth.AuthProperties;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.User;

@Configuration("securityConfig")
@EnableMethodSecurity
@EnableConfigurationProperties({AuthProperties.class, AuthBootstrapProperties.class})
@Import(UserActivitySecurityConfiguration.class)
public class SecurityConfig {
    @Bean
    public TokenAuthFilter tokenAuthFilter(AuthQueryUseCase authQueryUseCase, Environment environment,
            ObjectProvider<JdbcTemplate> jdbc, ObjectProvider<UserRepository> users) {
        if (ApplicationRole.read(environment) == ApplicationRole.WORKER
                && environment.getProperty("hgsdlc.worker.operator-recovery-enabled", Boolean.class, false)) {
            return new TokenAuthFilter(new WorkerSessionAuthenticator(jdbc.getObject(), users.getObject()));
        }
        return new TokenAuthFilter(authQueryUseCase);
    }

    @Bean
    // Журнал действий — необязательная зависимость: в урезанных security-контекстах тестов
    // его бинов нет, и фильтр должен собираться без них (просто ничего не записывая)
    public ApiKeyAuthFilter apiKeyAuthFilter(ApiKeyQueryUseCase apiKeyQueryUseCase,
                                             ObjectProvider<UserActivityRecorder> userActivityRecorder,
                                             ObjectProvider<AuditUserActivityProperties> auditUserActivityProperties,
                                             ObjectProvider<ServletRequestContextAdapter> requestContextAdapter) {
        return new ApiKeyAuthFilter(apiKeyQueryUseCase, userActivityRecorder.getIfAvailable(),
                auditUserActivityProperties.getIfAvailable(AuditUserActivityProperties::new).getApiKeyCoalesceSeconds(),
                requestContextAdapter.getIfAvailable());
    }

    @Bean
    public JsonAuthErrorHandler jsonAuthErrorHandler(ObjectMapper objectMapper,
                                                      ObjectProvider<AccessDeniedRecorder> accessDeniedRecorder) {
        return new JsonAuthErrorHandler(objectMapper, accessDeniedRecorder.getIfAvailable());
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   TokenAuthFilter tokenAuthFilter,
                                                   ApiKeyAuthFilter apiKeyAuthFilter,
                                                   AuditorScopeFilter auditorScopeFilter,
                                                   AppLogStreamAccessFilter appLogStreamAccessFilter,
                                                   ObjectProvider<JwtAuthFilter> jwtAuthFilterProvider,
                                                   JsonAuthErrorHandler jsonAuthErrorHandler,
                                                   AuthorizeUseCase authorization) throws Exception {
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
                        .requestMatchers("/h2-console/**").denyAll()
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
                                        && authorization.canViewAnalytics(user)))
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
                .addFilterBefore(tokenAuthFilter, UsernamePasswordAuthenticationFilter.class)
                // За всеми аутентифицирующими фильтрами: аудитору открыты только журнал и вход
                .addFilterAfter(auditorScopeFilter, UsernamePasswordAuthenticationFilter.class)
                // Отказ неоператору в журнале приложения пишется здесь — с кодом ответа, который получит клиент
                .addFilterAfter(appLogStreamAccessFilter, AuditorScopeFilter.class);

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
