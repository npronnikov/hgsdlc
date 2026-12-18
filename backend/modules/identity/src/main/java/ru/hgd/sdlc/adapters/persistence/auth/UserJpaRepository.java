package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserJpaRepository extends JpaRepository<UserPersistenceEntity, UUID> {
    Optional<UserPersistenceEntity> findByUsername(String username);

    // Один запрос с entity join (Hibernate 6): путь вызывается на каждый OIDC-запрос
    @Query("""
            select u from User u join IdentityLinkEntity l on l.userId = u.id
            where l.issuer = :issuer and l.subject = :subject
            """)
    Optional<UserPersistenceEntity> findByIdentityLink(@Param("issuer") String issuer, @Param("subject") String subject);

    List<UserPersistenceEntity> findAllByOrderByCreatedAtAsc();
    List<UserPersistenceEntity> findByTeamIdAndEnabledTrueOrderByCreatedAtAsc(UUID teamId);
    boolean existsByUsernameAndIdNot(String username, UUID id);

    @Query(value = "select exists(select 1 from users)", nativeQuery = true)
    boolean existsAny();
}
