package ru.hgd.sdlc.leakrepro;

import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapter;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.rest.settings.SettingsController;
import ru.hgd.sdlc.adapters.rest.settings.SettingsRestMapper;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.mcp.McpServerPreviewService;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsService;
import ru.hgd.sdlc.application.settings.port.in.CatalogRepairUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsCommandUseCase;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Репро + фикс (wf_68069663 #4): неограниченный кэш каталога моделей ACP + spawn-DoS.
 *
 * <p>Было: {@code AcpCodingAgentModelCatalogAdapter} — singleton-бин с приватным
 * {@code modelNamesCache} (обычный {@code HashMap}, без лимита размера и фоновой чистки).
 * Ключ кэша — {@code TextUtil.normalize(codingAgent)}, т.е. значение query-параметра
 * {@code coding_agent} эндпоинта GET /api/settings/coding-agent/models, не сверенное
 * ни с каким списком известных агентов. Любой аутентифицированный пользователь, перебирая
 * значения параметра, наращивал кэш без ограничений; каждый новый ключ дополнительно
 * порождал реальный ACP-процесс (spawn-DoS). TTL работал только лениво.
 *
 * <p>Фикс двухслойный:
 * <ul>
 *   <li>валидация на границе: {@code SettingsController.getCodingAgentModels} пропускает к
 *       адаптеру только агентов из YAML-каталога; неизвестные значения
 *       Reject-ятся {@link ValidationException} (HTTP 400 через GlobalExceptionHandler)
 *       ДО адаптера — нет роста кэша и нет запуска ACP-проба;</li>
 *   <li>защитная граница в адаптере: {@code modelNamesCache} (и {@code invalidationGenerations})
 *       — access-ordered LRU ({@code LinkedHashMap.removeEldestEntry}), жёсткий лимит
 *       {@code MODEL_CACHE_MAX_ENTRIES}; ленивый TTL сохранён, суммарный размер ограничен.</li>
 * </ul>
 *
 * <p>Тесты пиннят фикс. Контроллер собирается напрямую (моки зависимостей) поверх настоящего
 * {@code RunModelResolutionService} и настоящего адаптера с замоканным {@code AcpProcessLauncher}
 * (реальные процессы не запускаются, сессия отдаёт консервированный список моделей); часы
 * подменяются ticker-ом через пакетно-приватный конструктор адаптера (рефлексия).
 */
class AcpModelCatalogCacheUnboundedLeakReproTest {
    private static final Duration MODEL_CACHE_TTL = Duration.ofDays(1);
    private static final int DISTINCT_KEYS = 60;

    @TempDir
    Path tempDir;

    @Test
    void unknownCodingAgentRejectedAtControllerBoundaryWithoutCacheGrowthOrProbe() throws Exception {
        AtomicLong ticker = new AtomicLong();
        AcpProcessLauncher launcher = probeLauncher();
        AcpCodingAgentModelCatalogAdapter adapter = newAdapter(ticker, launcher);
        SettingsController controller = newController(adapter);

        // Произвольные значения coding_agent (в т.ч. «похожие на агентов») Reject-ятся на границе.
        for (String unknownAgent : new String[]{"probe-1", "claude;rm -rf", "qwen2", "no-such-agent"}) {
            ValidationException rejected = Assertions.assertThrows(
                    ValidationException.class,
                    () -> controller.getCodingAgentModels(null, unknownAgent),
                    "неизвестный coding_agent должен Reject-иться ValidationException (400): " + unknownAgent
            );
            Assertions.assertTrue(
                    rejected.getMessage().contains("coding_agent"),
                    "сообщение об ошибке указывает на параметр coding_agent"
            );
        }

        Assertions.assertEquals(
                0,
                modelNamesCacheOf(adapter).size(),
                "Reject на границе контроллера: кэш адаптера не растёт"
        );
        Mockito.verifyNoInteractions(launcher);
    }

    @Test
    void knownAgentsStillLoadAndServeFromSingleCacheEntry() throws Exception {
        AtomicLong ticker = new AtomicLong();
        AcpProcessLauncher launcher = probeLauncher();
        AcpCodingAgentModelCatalogAdapter adapter = newAdapter(ticker, launcher);
        SettingsController controller = newController(adapter);

        ticker.set(Duration.ofSeconds(1).toNanos());
        List<String> first = modelIds(controller.getCodingAgentModels(null, "qwen"));
        List<String> second = modelIds(controller.getCodingAgentModels(null, "Qwen"));

        Assertions.assertEquals(List.of("canned-model"), first, "валидный агент отдаёт каталог моделей");
        Assertions.assertEquals(List.of("canned-model"), second, "повторный запрос отдаётся из кэша");
        Map<String, Object> cache = modelNamesCacheOf(adapter);
        Assertions.assertEquals(1, cache.size(), "варианты регистра/нормализации сходятся в один ключ");
        Assertions.assertTrue(cache.containsKey("qwen"), "ключ кэша — нормализованное имя агента (qwen)");
        Mockito.verify(launcher, Mockito.times(1)).start(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void cacheSizeNeverExceedsLruCapEvenWhenValidationIsBypassed() throws Exception {
        AtomicLong ticker = new AtomicLong();
        AcpProcessLauncher launcher = probeLauncher();
        AcpCodingAgentModelCatalogAdapter adapter = newAdapter(ticker, launcher);
        int cap = modelCacheMaxEntries();

        Assertions.assertTrue(
                modelNamesCacheOf(adapter) instanceof LinkedHashMap,
                "кэш — access-ordered LRU (LinkedHashMap с removeEldestEntry), а не голый HashMap"
        );

        // Защитный слой: даже при прямом вызове адаптера с произвольными ключами
        // (валидация контроллера обойдена) размер кэша не превышает лимит.
        for (int i = 1; i <= DISTINCT_KEYS; i++) {
            ticker.set(Duration.ofSeconds(i).toNanos());
            Assertions.assertEquals(
                    List.of("canned-model"),
                    adapter.loadModels("probe-" + i).stream().map(AcpModelInfo::modelId).toList(),
                    "замоканный ACP-проб возвращает консервированную модель"
            );
            Assertions.assertTrue(
                    modelNamesCacheOf(adapter).size() <= cap,
                    "после " + i + " разных ключей размер кэша не превышает LRU-лимит " + cap
            );
        }

        Map<String, Object> cache = modelNamesCacheOf(adapter);
        Assertions.assertEquals(cap, cache.size(), "кэш насыщается ровно до лимита");
        Assertions.assertFalse(cache.containsKey("probe_1"), "самые старые ключи вытеснены LRU");
        Assertions.assertTrue(cache.containsKey("probe_" + DISTINCT_KEYS), "свежие ключи остаются");
        Mockito.verify(launcher, Mockito.times(DISTINCT_KEYS)).start(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
    }

    @Test
    void lazyTtlKeptButTotalFootprintStaysBounded() throws Exception {
        AtomicLong ticker = new AtomicLong();
        AcpProcessLauncher launcher = probeLauncher();
        AcpCodingAgentModelCatalogAdapter adapter = newAdapter(ticker, launcher);
        int cap = modelCacheMaxEntries();

        for (int i = 1; i <= cap + 5; i++) {
            ticker.set(Duration.ofSeconds(i).toNanos());
            adapter.loadModels("probe-" + i);
        }
        int startsAfterWarmup = cap + 5;
        Assertions.assertEquals(cap, modelNamesCacheOf(adapter).size());

        // Все закэшированные записи истекли (TTL = 1 день), но их никто не перезапрашивал.
        ticker.set(Duration.ofSeconds(cap + 5).toNanos() + MODEL_CACHE_TTL.toNanos() + Duration.ofSeconds(1).toNanos());

        // Ленивый TTL сохранён: повторный запрос того же ключа перепробивает его и перезакэширует.
        Assertions.assertEquals("canned-model", adapter.loadModels("probe-" + cap).getFirst().modelId());
        Mockito.verify(launcher, Mockito.times(startsAfterWarmup + 1)).start(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        );
        Assertions.assertEquals(
                cap,
                modelNamesCacheOf(adapter).size(),
                "после перепроба размер остаётся ограничен лимитом: рост в бесконечность невозможен"
        );
    }

    /** Лаунчер, который «запускает» ACP-проб без реального процесса и возвращает одну консервированную модель. */
    private AcpProcessLauncher probeLauncher() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Mockito.when(connection.newSession(Mockito.any(), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "probe-session",
                        new AcpClientSideConnection.SessionModelState(
                                List.of(new AcpClientSideConnection.ModelInfo("canned-model", "Canned Model", null)),
                                "canned-model"
                        )
                ));
        AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
        Mockito.when(launcher.start(
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(UUID.class),
                Mockito.eq(List.of()),
                Mockito.eq(Map.of()),
                Mockito.any(Duration.class)
        )).thenReturn(new AcpProcessLauncher.StartedAcpProcess(
                "probe-acp",
                Mockito.mock(Process.class),
                connection
        ));
        return launcher;
    }

    /** Пакетно-приватный конструктор на 8 аргументов — единственный, принимающий подменяемый ticker (часы). */
    private AcpCodingAgentModelCatalogAdapter newAdapter(AtomicLong ticker, AcpProcessLauncher launcher)
            throws Exception {
        List<Constructor<?>> fullConstructors = Arrays.stream(
                        AcpCodingAgentModelCatalogAdapter.class.getDeclaredConstructors())
                .filter(constructor -> constructor.getParameterCount() == 8)
                .toList();
        Assertions.assertEquals(1, fullConstructors.size(), "ожидаем ровно один 8-аргументный конструктор");
        Constructor<?> constructor = fullConstructors.getFirst();
        constructor.setAccessible(true);
        LongSupplier clock = ticker::get;
        Object[] constructorArgs = {
                launcher,
                Mockito.mock(AcpProcessManager.class),
                tempDir,
                Duration.ofSeconds(5),
                null,
                MODEL_CACHE_TTL,
                Duration.ofHours(1),
                clock
        };
        return (AcpCodingAgentModelCatalogAdapter) constructor.newInstance(constructorArgs);
    }

    /**
     * Контроллер эндпоинта GET /api/settings/coding-agent/models с реальным
     * {@code RunModelResolutionService} над адаптером — чтобы Reject на границе
     * демонстрировал отсутствие и кэширования, и запуска ACP-проба.
     */
    private SettingsController newController(AcpCodingAgentModelCatalogAdapter adapter) {
        RunModelResolutionService runModelResolutionService = new RunModelResolutionService(
                adapter,
                new ObjectMapper(),
                Mockito.mock(SettingsService.class)
        );
        SettingsQueryUseCase settings = Mockito.mock(SettingsQueryUseCase.class);
        var agents = ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport.fromApplicationConfig();
        Mockito.when(settings.isSupportedCodingAgent(Mockito.anyString()))
                .thenAnswer(call -> agents.isSupported(call.getArgument(0)));
        return new SettingsController(
                settings,
                Mockito.mock(SettingsCommandUseCase.class),
                Mockito.mock(CatalogRepairUseCase.class),
                Mockito.mock(SettingsRestMapper.class),
                Mockito.mock(ApiKeyCommandUseCase.class),
                Mockito.mock(ApiKeyQueryUseCase.class),
                Mockito.mock(AuthorizationService.class),
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(ScmProviderConfigService.class),
                Mockito.mock(McpSettingsService.class),
                Mockito.mock(McpServerPreviewService.class),
                runModelResolutionService
        );
    }

    private List<String> modelIds(SettingsController.CodingAgentModelsResponse response) {
        return response.models().stream().map(SettingsController.CodingAgentModelResponse::modelId).toList();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> modelNamesCacheOf(AcpCodingAgentModelCatalogAdapter adapter) throws Exception {
        Field cacheField = AcpCodingAgentModelCatalogAdapter.class.getDeclaredField("modelNamesCache");
        cacheField.setAccessible(true);
        return (Map<String, Object>) cacheField.get(adapter);
    }

    /** Лимит LRU-кэша читается рефлексией — тест пиннит ограниченность, не дублируя константу. */
    private int modelCacheMaxEntries() throws Exception {
        Field capField = AcpCodingAgentModelCatalogAdapter.class.getDeclaredField("MODEL_CACHE_MAX_ENTRIES");
        capField.setAccessible(true);
        return (Integer) capField.get(null);
    }
}
