package ru.hgd.sdlc.adapters.rest.useractivity;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.handler.MappedInterceptor;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityJournal;
import ru.hgd.sdlc.adapters.http.useractivity.UserActivityRoutes;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityHttpInterceptor;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Контракт привязки журнала к контроллерам: каждый маршрут, по которому журнал пишет действие
 * контроллера, принадлежит контроллеру журнала — классу, входящему в правило журнала
 * ({@link UserActivityHttpInterceptor#journals(Class)}): перехватчик пишет действие по обработчику
 * такого класса — по общему решению {@link UserActivityRoutes.Decision}, тем же, каким пишет
 * перехватчик. Контроллер вне правила с маршрутами вне
 * журнала (раздача интерфейса) обязан нести явный {@code @ActivityJournal(disabled = true)} — на классе
 * или на самом методе: так «не записывать» остаётся решением, а не забытой настройкой. Внутренние
 * контроллеры узла —
 * единственное исключение: это вызовы между частями платформы, действие человека записано на стороне
 * API, и «не записывать» для всего пакета решено здесь, а не пометкой на каждом классе — модуль
 * {@code worker} остаётся вне журнала.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ActivityJournalCoverageIntegrationTest {

    /** Пакет внутренних контроллеров узла: их маршруты журнал не ведёт по правилу пакета. */
    private static final String WORKER_INTERNAL_CONTROLLERS = "ru.hgd.sdlc.adapters.internal.worker.";

    private static final List<String> READ_VERBS = List.of("GET", "HEAD");

    @Autowired
    private ApplicationContext context;

    @Test
    void everyJournaledRouteBelongsToAControllerOfTheJournal() {
        Set<String> journaledRoutes = new TreeSet<>();
        List<String> uncovered = new ArrayList<>();
        RequestMappingHandlerMapping mappings = context.getBean("requestMappingHandlerMapping",
                RequestMappingHandlerMapping.class);
        Set<String> silentlyOutside = new TreeSet<>();
        Set<String> workerInternalRoutes = new TreeSet<>();
        mappings.getHandlerMethods().forEach((info, handler) -> {
            Set<String> paths = info.getPathPatternsCondition() != null
                    ? info.getPathPatternsCondition().getPatternValues() : info.getDirectPaths();
            for (String path : paths) {
                for (var method : info.getMethodsCondition().getMethods()) {
                    // то же решение, по которому перехватчик пишет событие: с аннотацией метода и правилом маршрута
                    UserActivityRoutes.Decision route = UserActivityRoutes.decide(handler.getMethod(), method.name(), path);
                    boolean journaled = route.journaled();
                    boolean controller = UserActivityHttpInterceptor.journals(handler.getBeanType());
                    if (journaled) {
                        journaledRoutes.add(method + " " + path);
                        if (!controller) {
                            uncovered.add(method + " " + path + " → " + handler.getBeanType().getName());
                        }
                    } else if (handler.getBeanType().getName().startsWith(WORKER_INTERNAL_CONTROLLERS)) {
                        workerInternalRoutes.add(method + " " + path);
                    } else if (!controller) {
                        // маршрут вне журнала на контроллере вне правила: контроль записан явно, а не забыт —
                        // аннотацией на классе или на самом методе
                        ActivityJournal marker = AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(),
                                ActivityJournal.class);
                        boolean markedOnMethod = UserActivityRoutes.EXCLUDED_BY_METHOD.equals(route.exclusion());
                        if ((marker == null || !marker.disabled()) && !markedOnMethod) {
                            silentlyOutside.add(method + " " + path + " → " + handler.getBeanType().getName());
                        }
                    }
                }
            }
        });
        // внутренние вызовы узла журнал не ведёт — по решению владельца продукта, записанному правилом пакета
        assertThat(workerInternalRoutes).isNotEmpty();
        assertThat(silentlyOutside).isEmpty();
        // контракт не пуст: в нём изменение, просмотр карточки проекта и обращение к журналу (список — не просмотр)
        assertThat(journaledRoutes).contains("POST /api/runs", "POST /api/projects", "GET /api/projects/{projectId}",
                "GET /api/user-activity", "POST /api/runs/{runId}/cancel");
        assertThat(uncovered).isEmpty();
    }

    /**
     * Чтение записывается как просмотр только по {@link UserActivityRoutes#VIEW_ROUTES}; всякое иное чтение
     * под {@code /api} отнесено к причине исключения — иначе новое чтение прошло бы молча, без решения.
     */
    @Test
    void everyReadRouteUnderApiIsAViewOrHasAnExclusionReason() {
        Set<String> views = new TreeSet<>();
        List<String> unclassified = new ArrayList<>();
        RequestMappingHandlerMapping mappings = context.getBean("requestMappingHandlerMapping",
                RequestMappingHandlerMapping.class);
        mappings.getHandlerMethods().forEach((info, handler) -> {
            Set<String> paths = info.getPathPatternsCondition() != null
                    ? info.getPathPatternsCondition().getPatternValues() : info.getDirectPaths();
            Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
            // маршрут без ограничения по методу отвечает и на чтение
            boolean anyMethod = methods.isEmpty();
            for (String path : paths) {
                for (String verb : READ_VERBS) {
                    if (!path.startsWith("/api/") || !(anyMethod || methods.contains(RequestMethod.valueOf(verb)))) {
                        continue;
                    }
                    UserActivityRoutes.Decision route = UserActivityRoutes.decide(handler.getMethod(), verb, path);
                    if (route.view()) {
                        views.add(UserActivityRoutes.shape(path));
                    } else if (route.exclusion() == null) {
                        unclassified.add(verb + " " + path + " → " + handler.getBeanType().getName());
                    }
                }
            }
        });
        // контракт не пуст: среди просмотров есть карточка проекта, файл запуска и поток журнала приложения
        assertThat(views).contains("projects/{}", "runs/{}/file", "app-logs/stream");
        assertThat(unclassified).isEmpty();
        // чтение самого журнала — не просмотр: карточка записи и субъекты фильтра идут по своему правилу журнала
        for (String path : List.of("/api/user-activity/{eventId}", "/api/user-activity/actors")) {
            UserActivityRoutes.Decision route = UserActivityRoutes.decide("GET", path);
            assertThat(route.exclusion()).as(path).isEqualTo(UserActivityRoutes.NOT_VIEW_JOURNAL);
            assertThat(route.kind()).as(path).isEqualTo(UserActivityRoutes.Kind.JOURNAL_ACCESS);
        }
    }

    /**
     * Отметка «запрос дошёл до контроллера» — последний перехватчик цепочки: успешный запрос без неё действием
     * не записывается, поэтому незарегистрированная отметка молча опустошила бы журнал.
     */
    @Test
    void handlerReachedMarkerIsTheLastInterceptorOfTheChain() {
        RequestMappingHandlerMapping mappings = context.getBean("requestMappingHandlerMapping",
                RequestMappingHandlerMapping.class);
        // цепочка перехватчиков в том порядке, в котором она применяется к маршрутам
        HandlerInterceptor[] adapted = ReflectionTestUtils.invokeMethod(mappings, "getAdaptedInterceptors");
        List<HandlerInterceptor> interceptors = Arrays.stream(adapted)
                .map(interceptor -> interceptor instanceof MappedInterceptor mapped ? mapped.getInterceptor() : interceptor)
                .toList();

        assertThat(interceptors).contains(UserActivityHttpInterceptor.HANDLER_REACHED);
        assertThat(interceptors.get(interceptors.size() - 1)).isSameAs(UserActivityHttpInterceptor.HANDLER_REACHED);
    }
}
