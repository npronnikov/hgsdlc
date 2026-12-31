package ru.hgd.sdlc.runtime;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Transactional
class ExternalKeyStorageTest {
    @Autowired ApiKeyRepository keys;
    @Autowired EntityManager persistence;

    @Test
    void actorIsIndependentOfIssuerAndSurvivesReload() {
        var projects = Set.of(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        for (var actor : Set.of(ApiKeyActor.system(), new ApiKeyActor(ApiKeyActor.Type.USER, UUID.randomUUID()))) {
            var id = UUID.randomUUID();
            keys.save(new ApiKeyEntity(id, "fixture", id.toString().substring(0, 16), "fixture-hash",
                    Instant.now().plusSeconds(120), Instant.now(), "issuer", projects, actor));
            persistence.flush();
            persistence.clear();
            var loaded = keys.findById(id).orElseThrow();
            assertThat(loaded.getKeyType()).isEqualTo(actor.keyType());
            assertThat(loaded.getActorUserId()).isEqualTo(actor.actorUserId());
            assertThat(loaded.getCreatedBy()).isEqualTo("issuer");
            assertThat(loaded.getAllowedProjectIds()).isEqualTo(projects);
        }
    }

    @Test
    void rejectsInvalidActorPairs() {
        assertThatThrownBy(() -> new ApiKeyActor(ApiKeyActor.Type.SYSTEM, UUID.randomUUID()))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new ApiKeyActor(ApiKeyActor.Type.USER, null))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new ApiKeyActor(null, null)).isInstanceOf(ValidationException.class);
    }
}
