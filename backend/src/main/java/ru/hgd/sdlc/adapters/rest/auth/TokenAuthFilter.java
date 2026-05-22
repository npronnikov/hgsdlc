package ru.hgd.sdlc.adapters.rest.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
import java.util.List;
public class TokenAuthFilter extends OncePerRequestFilter {
    private final AuthQueryUseCase authQueryUseCase;
    public TokenAuthFilter(AuthQueryUseCase authQueryUseCase) {
        this.authQueryUseCase = authQueryUseCase;
    }
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        SecurityContextHolder.clearContext();
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring("Bearer ".length());
            User user = authQueryUseCase.authenticate(token);
            if (user != null) {
                List<SimpleGrantedAuthority> authorities = user.getEffectiveRoles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()))
                        .toList();
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(user, null, authorities);
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        }
        filterChain.doFilter(request, response);
    }
}
