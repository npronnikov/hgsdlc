package ru.hgd.sdlc.bootstrap;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import ru.hgd.sdlc.adapters.rest.auth.ApiKeyAuthFilter;
import ru.hgd.sdlc.adapters.rest.auth.TokenAuthFilter;
import ru.hgd.sdlc.application.auth.AuthBootstrapProperties;
import ru.hgd.sdlc.application.auth.AuthProperties;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;

@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties({AuthProperties.class, AuthBootstrapProperties.class})
public class SecurityConfig {
    @Bean
    public TokenAuthFilter tokenAuthFilter(AuthQueryUseCase authQueryUseCase) {
        return new TokenAuthFilter(authQueryUseCase);
    }

    @Bean
    public ApiKeyAuthFilter apiKeyAuthFilter(ApiKeyQueryUseCase apiKeyQueryUseCase) {
        return new ApiKeyAuthFilter(apiKeyQueryUseCase);
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   TokenAuthFilter tokenAuthFilter,
                                                   ApiKeyAuthFilter apiKeyAuthFilter) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/", "/index.html", "/assets/**", "/favicon.ico", "/favicon.svg", "/manifest.webmanifest").permitAll()
                        .requestMatchers("/api/auth/login").permitAll()
                        .requestMatchers("/api/webhooks/in/**").permitAll()
                        .requestMatchers("/h2-console/**").permitAll()
                        .requestMatchers("/actuator/health").permitAll()
                        .requestMatchers("/api/external/v1/**").hasRole("API_KEY")
                        .requestMatchers("/api/analytics/**")
                        .hasAnyRole("ADMIN", "FLOW_CONFIGURATOR", "PRODUCT_OWNER", "TEAM_MEMBER")
                        .anyRequest().authenticated()
                )
                .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, authException) ->
                                response.sendError(HttpServletResponse.SC_UNAUTHORIZED)))
                .addFilterBefore(apiKeyAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(tokenAuthFilter, ApiKeyAuthFilter.class);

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
