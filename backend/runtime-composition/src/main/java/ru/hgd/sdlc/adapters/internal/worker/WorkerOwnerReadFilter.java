package ru.hgd.sdlc.adapters.internal.worker;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.List;

public final class WorkerOwnerReadFilter extends OncePerRequestFilter {
    private final WorkerOwnerReadProof proof;

    public WorkerOwnerReadFilter(WorkerOwnerReadProof proof) {
        this.proof = proof;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var credentials = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        if (credentials.stream().noneMatch(value -> value.startsWith(WorkerOwnerReadProof.SCHEME))) {
            chain.doFilter(request, response);
            return;
        }
        if (credentials.size() != 1 || !"POST".equals(request.getMethod()) || request.getQueryString() != null
                || SecurityContextHolder.getContext().getAuthentication() != null) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return;
        }

        String path = request.getRequestURI().substring(request.getContextPath().length());
        byte[] body = request.getInputStream().readNBytes(WorkerOwnerReadProof.MAX_REQUEST_BYTES + 1);
        User user;
        try {
            user = proof.verify(credentials.getFirst(), path, body);
        } catch (IllegalArgumentException | ForbiddenException | NotFoundException | AccessDeniedException invalid) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(user, null, List.of()));
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(replay(request, body), response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /** MVC must see exactly the bytes whose binding was verified, including the incarnation and item ID. */
    private static HttpServletRequest replay(HttpServletRequest request, byte[] body) {
        return new HttpServletRequestWrapper(request) {
            @Override
            public ServletInputStream getInputStream() {
                var data = new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    @Override public int read() { return data.read(); }
                    @Override public int read(byte[] b, int off, int len) { return data.read(b, off, len); }
                    @Override public boolean isFinished() { return data.available() == 0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) {
                        throw new UnsupportedOperationException("Owner read requests are synchronous");
                    }
                };
            }
        };
    }
}
