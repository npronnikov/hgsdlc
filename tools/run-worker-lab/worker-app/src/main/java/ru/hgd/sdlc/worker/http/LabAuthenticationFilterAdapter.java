package ru.hgd.sdlc.worker.http;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class LabAuthenticationFilterAdapter extends OncePerRequestFilter {
    private final byte[] publicAuthorization;
    private final byte[] internalAuthorization;

    public LabAuthenticationFilterAdapter(@Value("${lab.public-token}") String publicToken,
                                   @Value("${lab.internal-token}") String internalToken) {
        if (publicToken.length() < 20 || internalToken.length() < 20 || publicToken.equals(internalToken)) {
            throw new IllegalArgumentException("Lab requires two different tokens of at least 20 characters");
        }
        publicAuthorization = bearer(publicToken);
        internalAuthorization = bearer(internalToken);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        byte[] expected = request.getRequestURI().startsWith("/internal/") ? internalAuthorization : publicAuthorization;
        String header = request.getHeader("Authorization");
        if (header == null || !MessageDigest.isEqual(expected, header.getBytes(StandardCharsets.UTF_8))) {
            response.sendError(401);
            return;
        }
        chain.doFilter(request, response);
    }

    private static byte[] bearer(String token) {
        return ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
    }
}
