package ru.hgd.sdlc.adapters.http.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityResolver;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.servlet.HandlerMapping;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ForeignObjectDeniedException;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AccessDeniedRecorderTest {

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final ServletRequestContextAdapter contextAdapter = mock(ServletRequestContextAdapter.class);
    private final ActivityEntityResolver entityResolver = mock(ActivityEntityResolver.class);
    private final AccessDeniedRecorder accessDenied = new AccessDeniedRecorder(recorder,
            new DefaultActivityDetailsSanitizer(new ObjectMapper()), contextAdapter, entityResolver);

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void denialWithoutAKnownRouteKeepsTheRequestPathAndTheReason() {
        login("auditor", GlobalRole.AUDITOR);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/projects");
        when(contextAdapter.of(request, 403)).thenReturn(new ActivityRequestContext("203.0.113.5", "UA", "GET", "/api/projects", "r-1", 403));

        accessDenied.recordDenied(request, 403, "Auditor access is limited to the user activity journal");

        UserActivityRecord record = captured();
        assertThat(record.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(record.getAction()).isEqualTo("http.get");
        assertThat(record.getUserId()).isEqualTo("auditor");
        assertThat(record.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(record.getErrorCode()).isEqualTo("access_denied");
        assertThat(record.getErrorMessage()).isEqualTo("Auditor access is limited to the user activity journal");
        assertThat(record.getDetails()).containsEntry("resource", "/api/projects")
                .containsEntry("reason", "Auditor access is limited to the user activity journal");
        assertThat(record.getContext().statusCode()).isEqualTo(403);
    }

    @Test
    void failureToRecordARejectionLogsThePathMasked() {
        org.mockito.Mockito.doThrow(new IllegalStateException("journal down")).when(recorder).recordAfterRequest(any());
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(AccessDeniedRecorder.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            // токен в пути отклонённого запроса
            accessDenied.recordRejected(new MockHttpServletRequest("GET", "/api/settings/scm-providers/tok=opaque-canary-token"),
                    400, "rejected");

            // журнал приложения получает путь с той же маскировкой, что и событие
            assertThat(appender.list).singleElement().satisfies(event -> assertThat(event.getFormattedMessage())
                    .contains("user_activity_request_rejected_record_failed").contains("[redacted]")
                    .doesNotContain("opaque-canary-token"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void denialOnReadsIsRecordedWithTheRouteEntityAndAStableCode() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest(
                "GET", "/api/projects/11111111-1111-1111-1111-111111111111/mcp-servers/7");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/projects/{projectId}/mcp-servers/{id}");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                java.util.Map.of("projectId", "11111111-1111-1111-1111-111111111111", "id", "7"));

        accessDenied.recordDenied(request, 403, new AccessDeniedException("Not a team member"));

        UserActivityRecord record = captured();
        assertThat(record.getAction()).isEqualTo("projects.mcp_servers.get");
        assertThat(record.getEntityType()).isEqualTo("mcp_server");
        assertThat(record.getEntityId()).isEqualTo("7");
        assertThat(record.getProjectId()).isEqualTo(UUID.fromString("11111111-1111-1111-1111-111111111111"));
        assertThat(record.getErrorCode()).isEqualTo("access_denied");
        assertThat(record.getDetails()).containsEntry("resource", "/api/projects/{projectId}/mcp-servers/{id}");
    }

    @Test
    void secretLookingReasonIsMaskedAndLongReasonIsCut() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/api/projects/1");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/projects/{id}");

        accessDenied.recordDenied(request, 403, "api_token=" + "x".repeat(700) + " Authorization: Bearer abc");

        UserActivityRecord record = captured();
        assertThat(record.getErrorMessage()).doesNotContain("api_token=" + "x").doesNotContain("Bearer abc")
                .hasSizeLessThanOrEqualTo(500);
    }

    @Test
    void oneRequestLeavesOneDenialHoweverManyPointsSawIt() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/admin/users/1");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/admin/users/{userId}");

        accessDenied.recordDenied(request, 403, new AccessDeniedException("Access Denied"));
        accessDenied.recordDenied(request, 403, new AccessDeniedException("Access Denied"));

        verify(recorder).recordAfterRequest(any());
    }

    @Test
    void denialByRoleNamesTheRoleTheCheckRequired() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/admin/users/1");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/admin/users/{userId}");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, java.util.Map.of("userId", "1"));

        accessDenied.recordDenied(request, 403, new ForbiddenException("User management requires admin access", "ADMIN"));

        UserActivityRecord record = captured();
        assertThat(record.getDetails()).containsEntry("required_role", "ADMIN");
    }

    @Test
    void denialByTheAuditorFilterNamesEveryRoleButTheAuditor() {
        login("auditor", GlobalRole.AUDITOR);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/projects");

        accessDenied.recordDenied(request, 403, "Auditor access is limited to the user activity journal",
                "ADMIN, FLOW_CONFIGURATOR, PRODUCT_OWNER, TEAM_MEMBER, DEV, QA, SA");

        assertThat(captured().getDetails()).containsEntry("required_role",
                "ADMIN, FLOW_CONFIGURATOR, PRODUCT_OWNER, TEAM_MEMBER, DEV, QA, SA");
        assertThat(captured().getErrorCode()).isEqualTo("access_denied");
    }

    @Test
    void foreignObjectIsAJournalDenialWithItsStableCodeAndTheObject() {
        login("alice", GlobalRole.ADMIN);
        String projectId = "11111111-1111-1111-1111-111111111111";
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/projects/" + projectId + "/rules");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/projects/{projectId}/rules");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, java.util.Map.of("projectId", projectId));
        when(entityResolver.resolve("project", projectId))
                .thenReturn(java.util.Optional.of(new ActivityEntityResolver.Reference("Payments", null)));

        accessDenied.recordDenied(request, 404, new ForeignObjectDeniedException("Project not found: " + projectId));

        UserActivityRecord record = captured();
        assertThat(record.getErrorCode()).isEqualTo("access_denied_foreign_object");
        assertThat(record.getErrorMessage()).isEqualTo("Access to an object of another team is denied");
        // клиенту по-прежнему отвечают «не найдено», а журнал называет отказ отказом
        assertThat(record.getDetails()).containsEntry("reason", "Access to an object of another team is denied")
                .doesNotContainValue("Project not found: " + projectId);
        // код состояния ответа клиенту не меняется
        verify(contextAdapter).of(request, 404);
        assertThat(record.getEntityType()).isEqualTo("project");
        assertThat(record.getEntityId()).isEqualTo(projectId);
        assertThat(record.getEntityTitle()).isEqualTo("Payments");
        assertThat(record.getProjectId()).isEqualTo(UUID.fromString(projectId));
    }

    @Test
    void denialWithoutARoleKeepsTheGenericCodeAndTheCheckText() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/projects/11111111-1111-1111-1111-111111111111/runs");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/projects/{projectId}/runs");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                java.util.Map.of("projectId", "11111111-1111-1111-1111-111111111111"));

        accessDenied.recordDenied(request, 403, new ForbiddenException("TEAM_MEMBER cannot launch from product UI"));

        UserActivityRecord record = captured();
        assertThat(record.getErrorCode()).isEqualTo("access_denied");
        assertThat(record.getErrorMessage()).isEqualTo("TEAM_MEMBER cannot launch from product UI");
        assertThat(record.getDetails()).doesNotContainKey("required_role");
        // список вложенного ресурса без своего идентификатора — отказ в проекте
        assertThat(record.getEntityType()).isEqualTo("project");
        assertThat(record.getEntityId()).isEqualTo("11111111-1111-1111-1111-111111111111");
    }

    @Test
    void lookupFailureLeavesTheDenialWithTheIdentifierOnly() {
        login("alice", GlobalRole.ADMIN);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/runs/7");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/runs/{runId}");
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, java.util.Map.of("runId", "7"));
        when(entityResolver.resolve("run", "7")).thenThrow(new IllegalStateException("lookup failed"));

        accessDenied.recordDenied(request, 403, new AccessDeniedException("Access Denied"));

        assertThat(captured().getEntityId()).isEqualTo("7");
        assertThat(captured().getEntityTitle()).isNull();
    }

    @Test
    void anonymousRequestIsNotRecorded() {
        SecurityContextHolder.clearContext();

        accessDenied.recordDenied(new MockHttpServletRequest("GET", "/api/projects"), 403, "denied");

        verify(recorder, never()).recordAfterRequest(any());
    }

    @Test
    void auditFailureNeverReachesTheCaller() {
        login("alice", GlobalRole.ADMIN);
        org.mockito.Mockito.doThrow(new IllegalStateException("journal down"))
                .when(recorder).recordAfterRequest(any());

        accessDenied.recordDenied(new MockHttpServletRequest("GET", "/api/projects"), 403, "denied");

        verify(recorder).recordAfterRequest(any());
    }

    @Test
    void firewallRejectionIsRecordedAnonymouslyOnceEvenIfTheThreadKeepsALogin() {
        // экран срабатывает до аутентификации: вход в контексте нити — не актёр этого запроса
        login("alice", GlobalRole.ADMIN);
        String path = "/api/admin/users/../admin/users";
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        when(contextAdapter.of(request, 400))
                .thenReturn(new ActivityRequestContext("203.0.113.5", "UA", "GET", path, "r-1", 400));
        String reason = "The request was rejected because the URL contained a potentially malicious String \"../\"";

        accessDenied.recordRejected(request, 400, reason);
        accessDenied.recordRejected(request, 400, reason);

        UserActivityRecord record = captured();
        assertThat(record.getType()).isEqualTo(UserActivityType.ACCESS_DENIED);
        assertThat(record.getUserId()).isEqualTo("anonymous");
        assertThat(record.getDisplayName()).isEqualTo("anonymous");
        assertThat(record.getOnBehalfOf()).isNull();
        assertThat(record.getAction()).isEqualTo("http.get");
        assertThat(record.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(record.getErrorCode()).isEqualTo("request_rejected");
        assertThat(record.getErrorMessage()).isEqualTo(reason);
        assertThat(record.getDetails()).containsEntry("resource", path).containsEntry("reason", reason);
        assertThat(record.getContext().statusCode()).isEqualTo(400);
        // один запрос — одно событие
        verify(contextAdapter).of(request, 400);
    }

    @Test
    void firewallRejectionSurvivesAJournalFailure() {
        org.mockito.Mockito.doThrow(new IllegalStateException("journal down"))
                .when(recorder).recordAfterRequest(any());

        accessDenied.recordRejected(new MockHttpServletRequest("GET", "/api/admin/../x"), 400, "rejected");

        verify(recorder).recordAfterRequest(any());
    }

    private static void login(String username, GlobalRole role) {
        User user = User.builder().id(UUID.randomUUID()).username(username).displayName(username).globalRole(role).build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, java.util.List.of()));
    }

    private UserActivityRecord captured() {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).recordAfterRequest(captor.capture());
        return captor.getValue();
    }
}
