package ru.hgd.sdlc.domain.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "auth_bootstrap_state")
public class AuthBootstrapState {
    public static final short SINGLETON_ID = 1;

    @Id
    private short id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private AuthBootstrapStatus status;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "admin_user_id")
    private UUID adminUserId;

    public boolean isComplete() {
        return status == AuthBootstrapStatus.CREATED
                || status == AuthBootstrapStatus.ADOPTED_EXISTING;
    }

    public void markCreated(UUID userId, Instant completedAt) {
        this.status = AuthBootstrapStatus.CREATED;
        this.adminUserId = userId;
        this.completedAt = completedAt;
    }

    public void markAdoptedExisting(Instant completedAt) {
        this.status = AuthBootstrapStatus.ADOPTED_EXISTING;
        this.adminUserId = null;
        this.completedAt = completedAt;
    }
}
