package ru.hgd.sdlc.adapters.rest.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

import java.io.IOException;
import java.util.List;

public class ApiKeyAuthFilter extends OncePerRequestFilter {
    private static final String AUTH_SCHEME = "ApiKey ";

    private final ApiKeyQueryUseCase apiKeyQueryUseCase;

    public ApiKeyAuthFilter(ApiKeyQueryUseCase apiKeyQueryUseCase) {
        this.apiKeyQueryUseCase = apiKeyQueryUseCase;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith(AUTH_SCHEME)) {
            String rawToken = header.substring(AUTH_SCHEME.length()).strip();
            apiKeyQueryUseCase.authenticateApiKey(rawToken).ifPresent(key -> {
                var auth = new UsernamePasswordAuthenticationToken(
                        new ApiKeyPrincipal(key),
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_API_KEY"))
                );
                SecurityContextHolder.getContext().setAuthentication(auth);
            });
        }
        filterChain.doFilter(request, response);
    }

    public record ApiKeyPrincipal(ApiKeyEntity apiKey) {
        public java.util.Set<String> allowedProjectIds() {
            return apiKey.getAllowedProjectIds();
        }
    }
}
