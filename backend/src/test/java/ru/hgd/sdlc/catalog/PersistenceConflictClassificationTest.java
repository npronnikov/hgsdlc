package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.adapters.persistence.catalog.TagProvisioningAdapter;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.catalog.skill.TagEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * P01/P02: классификация persistence-конфликтов на реальных transaction
 * boundaries (H2 в PostgreSQL-режиме): известный concurrent first-create -> 409,
 * неизвестный DB failure -> исходное исключение (5xx), tag get-or-create гонка
 * не даёт необъяснимого 500.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class PersistenceConflictClassificationTest {

    @Autowired
    private WorkflowRepository flows;

    @Autowired
    private TagProvisioningAdapter tagProvisioning;

    private FlowVersion flow(String canonicalName, String savedBy) {
        return FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId(canonicalName.split("@")[0])
                .version("1.0")
                .canonicalName(canonicalName)
                .status(FlowStatus.DRAFT)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .title("race test")
                .startNodeId("start")
                .codingAgent("codex")
                .flowYaml("id: race\n")
                .savedBy(savedBy)
                .savedAt(Instant.now())
                .build();
    }

    @Test
    void concurrentFirstCreateOfSameCanonicalNameBecomesConflict() {
        String canonical = "p01-race-flow-" + UUID.randomUUID() + "@1.0";
        flows.save(flow(canonical, "tester"));
        // «конкурент» уже закоммичен — повторная вставка того же canonical_name
        // классифицируется как известный duplicate-conflict, а не 500
        assertThatThrownBy(() -> flows.save(flow(canonical, "tester")))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("created concurrently");
    }

    @Test
    void unknownIntegrityFailureIsNotMaskedAsConflict() {
        String canonical = "p02-unknown-" + UUID.randomUUID() + "@1.0";
        // unique ok, но saved_by NOT NULL — неизвестное нарушение остаётся DIVE (5xx)
        assertThatThrownBy(() -> flows.save(flow(canonical, null)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .isNotInstanceOf(ConflictException.class);
    }

    @Test
    void tagGetOrCreateRaceIsResolvedWithoutError() {
        String code = "p01-race-tag-" + UUID.randomUUID();
        TagEntity tag = TagEntity.builder().code(code).name(code)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        tagProvisioning.createTags(List.of(tag));
        // «конкурент» уже вставил тот же код: DIVE -> повторное чтение -> гонка закрыта
        TagEntity same = TagEntity.builder().code(code).name(code)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        assertThatCode(() -> tagProvisioning.createTags(List.of(same)))
                .doesNotThrowAnyException();
    }
}
