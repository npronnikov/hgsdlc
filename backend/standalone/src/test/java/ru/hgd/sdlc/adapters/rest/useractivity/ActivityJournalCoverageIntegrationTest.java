package ru.hgd.sdlc.adapters.rest.useractivity;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.handler.MappedInterceptor;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import ru.hgd.sdlc.adapters.http.useractivity.UserActivityRoutes;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityHttpInterceptor;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.LoaderOptions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.Map;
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
 * перехватчик. Контроллер вне правила, которому принадлежат маршруты вне журнала (раздача интерфейса),
 * назван явно в списке {@link #CONTROLLERS_OUTSIDE_THE_JOURNAL}: так «не записывать» остаётся решением,
 * а не забытой настройкой. Внутренние контроллеры узла —
 * второе исключение: это вызовы между частями платформы, действие человека записано на стороне
 * API, и «не записывать» для всего пакета решено здесь, а не в списке по каждому классу — модуль
 * {@code worker} остаётся вне журнала.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ActivityJournalCoverageIntegrationTest {

    /** Пакет внутренних контроллеров узла: их маршруты журнал не ведёт по правилу пакета. */
    private static final String WORKER_INTERNAL_CONTROLLERS = "ru.hgd.sdlc.adapters.internal.worker.";

    /** Контроллеры вне правила журнала с маршрутами вне журнала: «не записывать» — решение, записанное здесь. */
    private static final Set<String> CONTROLLERS_OUTSIDE_THE_JOURNAL = Set.of(
            // раздача интерфейса — не действие пользователя
            "ru.hgd.sdlc.bootstrap.StaticFrontendController");

    private static final List<String> READ_VERBS = List.of("GET", "HEAD");

    @Autowired
    private ApplicationContext context;

    @Test
    void allExternalOpenApiOperationsHaveExplicitActivityPolicyAndAMvcHandler() throws IOException {
        var spec = Path.of("../docs/spec/external-api/openapi.yaml");
        try (var input = Files.newInputStream(spec)) {
            Map<String, Object> document = new Yaml(new SafeConstructor(new LoaderOptions())).load(input);
            var expected = new TreeSet<String>();
            var paths = (Map<?, ?>) document.get("paths");
            String prefix = (String) ((Map<?, ?>) ((List<?>) document.get("servers")).getFirst()).get("url");
            assertThat(prefix).isEqualTo("/api/external/v1");
            paths.forEach((path, operations) -> ((Map<?, ?>) operations).forEach((method, definition) -> {
                if (definition instanceof Map<?, ?> operation && operation.containsKey("operationId")) {
                    expected.add(method.toString().toUpperCase(java.util.Locale.ROOT) + " "
                            + UserActivityRoutes.shape(prefix + path));
                }
            }));
            assertThat(expected).hasSize(24);
            var registered = new TreeSet<String>();
            var mappings = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
            mappings.getHandlerMethods().forEach((info, handler) -> {
                var patterns = info.getPathPatternsCondition() != null
                        ? info.getPathPatternsCondition().getPatternValues() : info.getDirectPaths();
                for (String path : patterns) {
                    if (!path.startsWith(prefix + "/")) continue;
                    assertThat(info.getMethodsCondition().getMethods()).as(path).isNotEmpty();
                    for (var method : info.getMethodsCondition().getMethods()) {
                        var key = method.name() + " " + UserActivityRoutes.shape(path);
                        assertThat(registered.add(key)).as(key).isTrue();
                        var route = UserActivityRoutes.decide(method.name(), path);
                        assertThat(route.journaled() || route.exclusion() != null).as(key).isTrue();
                        if (route.journaled()) {
                            assertThat(UserActivityHttpInterceptor.journals(handler.getBeanType())).as(key).isTrue();
                            assertThat(route.action()).as(key).isNotBlank();
                        } else {
                            assertThat(method).as(key).isEqualTo(RequestMethod.GET);
                        }
                    }
                }
            });
            assertThat(registered).containsExactlyElementsOf(expected);
        }
    }

    @Test
    void everyJournaledRouteBelongsToAControllerOfTheJournal() {
        Set<String> journaledRoutes = new TreeSet<>();
        List<String> uncovered = new ArrayList<>();
        RequestMappingHandlerMapping mappings = context.getBean("requestMappingHandlerMapping",
                RequestMappingHandlerMapping.class);
        Set<String> silentlyOutside = new TreeSet<>();
        Set<String> listedControllers = new TreeSet<>();
        Set<String> workerInternalRoutes = new TreeSet<>();
        mappings.getHandlerMethods().forEach((info, handler) -> {
            Set<String> paths = info.getPathPatternsCondition() != null
                    ? info.getPathPatternsCondition().getPatternValues() : info.getDirectPaths();
            for (String path : paths) {
                for (var method : info.getMethodsCondition().getMethods()) {
                    // то же решение, по которому перехватчик пишет событие
                    UserActivityRoutes.Decision route = UserActivityRoutes.decide(method.name(), path);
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
                        // маршрут вне журнала на контроллере вне правила: «не записывать» записано здесь, а не забыто
                        String type = handler.getBeanType().getName();
                        if (CONTROLLERS_OUTSIDE_THE_JOURNAL.contains(type)) {
                            listedControllers.add(type);
                        } else {
                            silentlyOutside.add(method + " " + path + " → " + type);
                        }
                    }
                }
            }
        });
        // внутренние вызовы узла журнал не ведёт — по решению владельца продукта, записанному правилом пакета
        assertThat(workerInternalRoutes).isNotEmpty();
        assertThat(silentlyOutside).isEmpty();
        // список не протух: каждый названный в нём контроллер на месте и ведёт маршруты
        assertThat(listedControllers).containsExactlyInAnyOrderElementsOf(CONTROLLERS_OUTSIDE_THE_JOURNAL);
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
                    UserActivityRoutes.Decision route = UserActivityRoutes.decide(verb, path);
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
