package ru.hgd.sdlc.adapters.rest.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.auth.command.LogoutCommand;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.auth.port.in.AuthCommandUseCase;
import ru.hgd.sdlc.domain.auth.User;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthCommandUseCase authCommandUseCase;
    private final AuthRestMapper mapper;

    public AuthController(AuthCommandUseCase authCommandUseCase, AuthRestMapper mapper) {
        this.authCommandUseCase = authCommandUseCase;
        this.mapper = mapper;
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return mapper.toAuthResponse(authCommandUseCase.login(mapper.toLoginCommand(request)));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest httpRequest) {
        String token = resolveToken(httpRequest);
        authCommandUseCase.logout(new LogoutCommand(token));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public AuthUserResponse me(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof User user)) {
            throw new AuthException("Unauthorized");
        }
        return mapper.toAuthUserResponse(user);
    }
    private String resolveToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            return null;
        }
        return header.substring("Bearer ".length());
    }

}
