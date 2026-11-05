package ru.hgd.sdlc.application.webhook.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V08: name/header_name 128, display_name 255, url/token 2048 — structured
 * violations до записи; токен не отражается, мутаций нет.
 */
class HookManagementServiceStorageTest {

    private final WebhookRepository webhookRepository = mock(WebhookRepository.class);
    private final ProjectRepository projects = mock(ProjectRepository.class);
    private final HookManagementService service = new HookManagementService(webhookRepository, projects);
    private final UUID projectId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        when(projects.findById(projectId)).thenReturn(Optional.of(mock(Project.class)));
        when(webhookRepository.findOutboundHookByProjectIdAndName(any(), anyString()))
                .thenReturn(Optional.empty());
        when(webhookRepository.saveOutboundHook(any(OutboundHookEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    private OutboundHookEntity create(String name, String displayName, String url,
                                      String headerName, String token) {
        return service.createOutbound(projectId, name, displayName, url, "POST", "RUN_STARTED", headerName, token);
    }

    @Test
    void fieldsAtLimitsAreAccepted() {
        create("h" + "a".repeat(126) + "k", "d".repeat(255), "https://x/" + "p".repeat(2038),
                "X-" + "a".repeat(126), "SENTINEL-" + "t".repeat(2039));
        verify(webhookRepository).saveOutboundHook(any(OutboundHookEntity.class));
    }

    @Test
    void configurationStringsAreNormalizedBeforeStorage() {
        OutboundHookEntity saved = create("  hook  ", "  Display  ", "  https://x/hook  ",
                "  X-Token  ", "  secret-value  ");
        assertThat(saved.getName()).isEqualTo("hook");
        assertThat(saved.getDisplayName()).isEqualTo("Display");
        assertThat(saved.getUrl()).isEqualTo("https://x/hook");
        assertThat(saved.getHeaderName()).isEqualTo("X-Token");
        assertThat(saved.getToken()).isEqualTo("secret-value");
    }

    @Test
    void nameOverLimitRejectedWithoutSave() {
        assertThatThrownBy(() -> create("h" + "a".repeat(127) + "k", "d", "https://x", null, null))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    ValidationViolation violation = ex.getViolations().get(0);
                    assertThat(violation.code()).isEqualTo("max_length");
                    assertThat(violation.path()).isEqualTo("/name");
                });
        verify(webhookRepository, never()).saveOutboundHook(any());
    }

    @Test
    void displayNameOverLimitRejectedWithoutSave() {
        assertThatThrownBy(() -> create("hook", "d".repeat(256), "https://x", null, null))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).path()).isEqualTo("/display_name"));
        verify(webhookRepository, never()).saveOutboundHook(any());
    }

    @Test
    void urlOverLimitRejectedWithoutSave() {
        assertThatThrownBy(() -> create("hook", "d", "https://x/" + "p".repeat(2039), null, null))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).path()).isEqualTo("/url"));
        verify(webhookRepository, never()).saveOutboundHook(any());
    }

    @Test
    void tokenOverLimitRejectedWithoutSaveAndWithoutEcho() {
        String sentinelToken = "SENTINEL-" + "t".repeat(2041);
        assertThatThrownBy(() -> create("hook", "d", "https://x", null, sentinelToken))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    assertThat(ex.getViolations().get(0).path()).isEqualTo("/token");
                    // секрет не попадает ни в message, ни в violations
                    assertThat(ex.getMessage()).doesNotContain("SENTINEL");
                    assertThat(ex.getViolations()).allSatisfy(v ->
                            assertThat(v.message()).doesNotContain("SENTINEL"));
                });
        verify(webhookRepository, never()).saveOutboundHook(any());
    }

    @Test
    void headerNameOverLimitRejectedWithoutSave() {
        assertThatThrownBy(() -> create("hook", "d", "https://x", "X-" + "a".repeat(127), null))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).path()).isEqualTo("/header_name"));
        verify(webhookRepository, never()).saveOutboundHook(any());
    }
}
