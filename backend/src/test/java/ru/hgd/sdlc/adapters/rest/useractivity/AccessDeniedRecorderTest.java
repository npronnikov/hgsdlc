package ru.hgd.sdlc.adapters.rest.useractivity;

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
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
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
    private final AccessDeniedRecorder accessDenied =
            new AccessDeniedRecorder(recorder, new ActivityDetailsSanitizer(new ObjectMapper()), contextAdapter);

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
    void denialOnReadsIsRecordedWithTheRouteEntityAndTheExceptionName() {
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
        assertThat(record.getErrorCode()).isEqualTo("AccessDeniedException");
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
