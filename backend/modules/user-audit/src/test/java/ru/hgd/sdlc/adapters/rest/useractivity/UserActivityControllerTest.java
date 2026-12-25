package ru.hgd.sdlc.adapters.rest.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.useractivity.model.UserActivityActor;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.application.useractivity.service.UserActivityFacts;
import ru.hgd.sdlc.application.useractivity.service.UserActivityQueryService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Карточка записи и субъекты журнала: право — как у списка, вид строки — по праву читателя, запись события — не здесь. */
class UserActivityControllerTest {

    private static final Instant NOW = Instant.parse("2026-11-23T10:15:30Z");

    private final UserActivityQueryService queryService = mock(UserActivityQueryService.class);
    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final UserActivityController controller = new UserActivityController(queryService, recorder,
            new UserActivityRestMapper(json), mock(ActivityRequestContextPort.class));

    private final User auditor = user("audit", GlobalRole.AUDITOR);
    private final User admin = user("admin", GlobalRole.ADMIN);
    private final User member = user("bob", null);

    @Test
    void cardOfTheAuditorIsTheWholeEventAndOfTheAdminTheFact() throws Exception {
        UserActivityEventEntity whole = event();
        when(queryService.canViewContext(auditor)).thenReturn(true);
        when(queryService.canViewContext(admin)).thenReturn(false);
        when(queryService.card(41, auditor)).thenReturn(whole);
        when(queryService.card(41, admin)).thenReturn(UserActivityFacts.of(whole));

        JsonNode asAuditor = json.readTree(json.writeValueAsString(controller.card("41", auditor)));
        JsonNode asAdmin = json.readTree(json.writeValueAsString(controller.card(" 41 ", admin)));

        // та же запись, что в списке аудитора: контекст, данные и служебные столбцы
        assertThat(asAuditor.path("seq").asLong()).isEqualTo(41);
        assertThat(asAuditor.path("user_id").asText()).isEqualTo("alice");
        assertThat(asAuditor.path("ip").asText()).isEqualTo("10.0.0.1");
        assertThat(asAuditor.path("details").path("name").asText()).isEqualTo("alice");
        assertThat(asAuditor.has("masked")).isFalse();
        // та же строка факта, что в списке администратора: ровно поля факта, без контекста
        List<String> adminFields = new ArrayList<>();
        asAdmin.fieldNames().forEachRemaining(adminFields::add);
        assertThat(adminFields).containsExactlyElementsOf(UserActivityFacts.FIELDS);
        assertThat(asAdmin.path("action").asText()).isEqualTo("admin.user.created");
        assertThat(asAdmin.has("user_id")).isFalse();
        // событие доступа к журналу пишет перехватчик: контроллер его не повторяет
        verifyNoInteractions(recorder);
    }

    @Test
    void cardIsRefusedBeforeTheAddressIsRead() {
        doThrow(new ForbiddenException("User activity journal is available to administrators and auditors only", "ADMIN, AUDITOR"))
                .when(queryService).requireViewer(member);

        assertThatThrownBy(() -> controller.card("not-a-number", member)).isInstanceOf(ForbiddenException.class);

        verify(queryService, never()).card(anyLong(), any());
        verify(queryService, never()).canViewContext(any());
    }

    // записи нет или в адресе не номер — одно «не найдено»: клиент не узнаёт, какие номера существуют
    @Test
    void addressWithoutARowNumberIsNotFound() {
        assertThatThrownBy(() -> controller.card("not-a-number", auditor)).isInstanceOf(NotFoundException.class);

        verify(queryService, never()).card(anyLong(), any());
    }

    @Test
    void actorsAreTheLoginsAndNamesTheServiceReturned() throws Exception {
        when(queryService.actors("ali", 5, auditor)).thenReturn(List.of(new UserActivityActor("alice", "Alice")));

        JsonNode body = json.readTree(json.writeValueAsString(controller.actors("ali", 5, auditor)));

        assertThat(body).hasSize(1);
        assertThat(body.get(0).path("user_id").asText()).isEqualTo("alice");
        assertThat(body.get(0).path("username_snapshot").asText()).isEqualTo("Alice");
        assertThat(body.get(0)).hasSize(2);
        verifyNoInteractions(recorder);
    }

    // администратору выбор субъекта закрыт — отказ приходит из службы чтения, до всякого запроса к хранилищу
    @Test
    void actorsOfAnAdminAreRefusedByTheService() {
        when(queryService.actors(eq("ali"), anyInt(), eq(admin)))
                .thenThrow(new ForbiddenException("Journal lookup of actors is available to auditors only", "AUDITOR"));

        assertThatThrownBy(() -> controller.actors("ali", 20, admin)).isInstanceOf(ForbiddenException.class);
    }

    private static UserActivityEventEntity event() {
        return UserActivityEventEntity.builder().seq(41).occurredAt(NOW).userId("alice").usernameSnapshot("Alice")
                .eventType(UserActivityType.USER_MUTATION).action("admin.user.created").ip("10.0.0.1")
                .result(ActivityResult.SUCCESS).statusCode(200).detailsJson("{\"name\":\"alice\"}").build();
    }

    private static User user(String username, GlobalRole globalRole) {
        return User.builder().username(username).displayName(username).enabled(true).globalRole(globalRole).build();
    }
}
