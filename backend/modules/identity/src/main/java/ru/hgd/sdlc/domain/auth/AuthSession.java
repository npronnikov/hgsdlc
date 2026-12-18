package ru.hgd.sdlc.domain.auth;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuthSession {
    private UUID id;

    private User user;

    private String token;

    private Instant expiresAt;

    private Instant createdAt;
}
