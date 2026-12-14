package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.AcpModelProbeException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

@Component
@Profile("!e2e & !test")
public class AcpCodingAgentModelCatalogAdapter implements CodingAgentModelCatalogPort {
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration MODEL_CACHE_TTL = Duration.ofDays(1);
    private static final Duration MODEL_CACHE_REFRESH_ON_MISS_MIN_AGE = Duration.ofHours(1);

    /**
     * Жёсткий лимит записей кэшей каталога моделей (wf_68069663 #4): заметно больше числа
     * легитимных агентов (claude/qwen/gigacode/codex/opencode), но достаточно мал, чтобы
     * ограничить память даже при обходе валидации контроллера.
     */
    private static final int MODEL_CACHE_MAX_ENTRIES = 16;

    @Value("${hgsdlc.application.role:standalone}")
    private String applicationRole = "standalone";

    private final AcpAgentModelProbe probe;
    private final long modelCacheTtlNanos;
    private final long refreshOnMissMinAgeNanos;
    private final LongSupplier ticker;
    private final Object cacheLock = new Object();
    private final Map<String, CachedModels> modelNamesCache = boundedLruMap();
    private final Map<String, Long> invalidationGenerations = boundedLruMap();
    private final ConcurrentHashMap<String, CompletableFuture<List<AcpModelInfo>>> inFlightProbes =
            new ConcurrentHashMap<>();

    private record CachedModels(
            List<AcpModelInfo> models,
            long loadedAtNanos,
            long expiresAtNanos,
            long lastRefreshAttemptAtNanos
    ) {
        private CachedModels {
            models = List.copyOf(models);
        }

        private CachedModels withRefreshAttempt(long attemptedAtNanos) {
            return new CachedModels(models, loadedAtNanos, expiresAtNanos, attemptedAtNanos);
        }
    }

    /**
     * Access-ordered LRU с жёстким лимитом записей (wf_68069663 #4): даже если мимо валидации
     * контроллера в адаптер попадут произвольные ключи, кэш не растёт без ограничений.
     * Все обращения к таким картам идут под {@code cacheLock}, поэтому переупорядочивание
     * при get/put потокобезопасно.
     */
    private static <K, V> Map<K, V> boundedLruMap() {
        return new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > MODEL_CACHE_MAX_ENTRIES;
            }
        };
    }

    private record RefreshPermit(long generation) {
    }

    private enum ProbeMode {
        READ_THROUGH,
        FORCE_REFRESH
    }

    @Autowired
    public AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            RunWorkspaceBootstrap workspaceBootstrap,
            @Value("${runtime.model-names-cache.ttl:24h}") Duration modelCacheTtl,
            @Value("${runtime.model-names-cache.refresh-on-miss-min-age:1h}") Duration refreshOnMissMinAge
    ) {
        this(
                launcher,
                processManager,
                Path.of(System.getProperty("java.io.tmpdir")),
                PROBE_TIMEOUT,
                workspaceBootstrap,
                modelCacheTtl,
                refreshOnMissMinAge,
                System::nanoTime
        );
    }

    AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            Path temporaryRoot
    ) {
        this(launcher, processManager, temporaryRoot, PROBE_TIMEOUT, null);
    }

    AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            Path temporaryRoot,
            Duration probeTimeout
    ) {
        this(launcher, processManager, temporaryRoot, probeTimeout, null);
    }

    AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            Path temporaryRoot,
            Duration probeTimeout,
            RunWorkspaceBootstrap workspaceBootstrap
    ) {
        this(
                launcher,
                processManager,
                temporaryRoot,
                probeTimeout,
                workspaceBootstrap,
                MODEL_CACHE_TTL,
                MODEL_CACHE_REFRESH_ON_MISS_MIN_AGE,
                System::nanoTime
        );
    }

    AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            Path temporaryRoot,
            Duration probeTimeout,
            RunWorkspaceBootstrap workspaceBootstrap,
            Duration modelCacheTtl,
            LongSupplier ticker
    ) {
        this(
                launcher,
                processManager,
                temporaryRoot,
                probeTimeout,
                workspaceBootstrap,
                modelCacheTtl,
                MODEL_CACHE_REFRESH_ON_MISS_MIN_AGE,
                ticker
        );
    }

    AcpCodingAgentModelCatalogAdapter(
            AcpProcessLauncher launcher,
            AcpProcessManager processManager,
            Path temporaryRoot,
            Duration probeTimeout,
            RunWorkspaceBootstrap workspaceBootstrap,
            Duration modelCacheTtl,
            Duration refreshOnMissMinAge,
            LongSupplier ticker
    ) {
        if (modelCacheTtl == null || modelCacheTtl.isZero() || modelCacheTtl.isNegative()) {
            throw new IllegalArgumentException("model cache TTL must be positive");
        }
        if (refreshOnMissMinAge == null || refreshOnMissMinAge.isNegative()) {
            throw new IllegalArgumentException("model cache refresh-on-miss minimum age must not be negative");
        }
        this.probe = new AcpAgentModelProbe(launcher, processManager, temporaryRoot, probeTimeout, workspaceBootstrap);
        this.modelCacheTtlNanos = modelCacheTtl.toNanos();
        this.refreshOnMissMinAgeNanos = refreshOnMissMinAge.toNanos();
        this.ticker = ticker;
    }

    @Override
    public List<AcpModelInfo> loadModels(String codingAgent) {
        String probeKey = TextUtil.normalize(codingAgent);
        List<AcpModelInfo> cached = cachedModels(probeKey);
        if (cached != null) {
            return cached;
        }
        return probeShared(codingAgent, probeKey, ProbeMode.READ_THROUGH, 0L);
    }

    @Override
    public Optional<List<AcpModelInfo>> refreshModelsIfDue(String codingAgent) {
        String probeKey = TextUtil.normalize(codingAgent);
        RefreshPermit permit = reserveRefreshIfDue(probeKey);
        if (permit == null) {
            return Optional.empty();
        }
        return Optional.of(probeShared(
                codingAgent,
                probeKey,
                ProbeMode.FORCE_REFRESH,
                permit.generation()
        ));
    }

    private List<AcpModelInfo> probeShared(
            String codingAgent,
            String probeKey,
            ProbeMode mode,
            long reservedGeneration
    ) {
        CompletableFuture<List<AcpModelInfo>> ownedProbe = new CompletableFuture<>();
        CompletableFuture<List<AcpModelInfo>> existingProbe = inFlightProbes.putIfAbsent(probeKey, ownedProbe);
        if (existingProbe != null) {
            return awaitProbe(existingProbe);
        }
        try {
            if (mode == ProbeMode.READ_THROUGH) {
                List<AcpModelInfo> cached = cachedModels(probeKey);
                if (cached != null) {
                    ownedProbe.complete(cached);
                    return cached;
                }
            }
            long generation = mode == ProbeMode.READ_THROUGH
                    ? generationOf(probeKey)
                    : reservedGeneration;
            List<AcpModelInfo> models;
            try {
                models = List.copyOf(probeModels(codingAgent));
            } catch (AcpModelProbeException failure) {
                throw RunModelException.catalogUnavailable();
            }
            cacheIfCurrent(probeKey, generation, models);
            ownedProbe.complete(models);
            return models;
        } catch (RuntimeException | Error ex) {
            ownedProbe.completeExceptionally(ex);
            throw ex;
        } finally {
            inFlightProbes.remove(probeKey, ownedProbe);
        }
    }

    @Override
    public void invalidateModels(String codingAgent) {
        String key = TextUtil.normalize(codingAgent);
        synchronized (cacheLock) {
            invalidationGenerations.merge(key, 1L, Long::sum);
            modelNamesCache.remove(key);
            inFlightProbes.remove(key);
        }
    }

    @Override
    public void invalidateAllModels() {
        synchronized (cacheLock) {
            Set<String> invalidatedKeys = new HashSet<>(modelNamesCache.keySet());
            invalidatedKeys.addAll(inFlightProbes.keySet());
            invalidatedKeys.forEach(key -> invalidationGenerations.merge(key, 1L, Long::sum));
            modelNamesCache.clear();
            inFlightProbes.clear();
        }
    }

    private List<AcpModelInfo> cachedModels(String key) {
        long now = ticker.getAsLong();
        synchronized (cacheLock) {
            CachedModels cached = modelNamesCache.get(key);
            if (cached == null) {
                return null;
            }
            if (now - cached.expiresAtNanos() >= 0) {
                modelNamesCache.remove(key);
                return null;
            }
            return cached.models();
        }
    }

    private RefreshPermit reserveRefreshIfDue(String key) {
        long now = ticker.getAsLong();
        synchronized (cacheLock) {
            CachedModels cached = modelNamesCache.get(key);
            if (cached == null) {
                return null;
            }
            if (now - cached.expiresAtNanos() >= 0) {
                modelNamesCache.remove(key);
                return null;
            }
            long referenceTime = Math.max(cached.loadedAtNanos(), cached.lastRefreshAttemptAtNanos());
            if (now - referenceTime < refreshOnMissMinAgeNanos) {
                return null;
            }
            modelNamesCache.put(key, cached.withRefreshAttempt(now));
            return new RefreshPermit(invalidationGenerations.getOrDefault(key, 0L));
        }
    }

    private long generationOf(String key) {
        synchronized (cacheLock) {
            return invalidationGenerations.getOrDefault(key, 0L);
        }
    }

    private void cacheIfCurrent(String key, long generation, List<AcpModelInfo> models) {
        if (models.isEmpty()) {
            return;
        }
        long loadedAt = ticker.getAsLong();
        synchronized (cacheLock) {
            if (generation == invalidationGenerations.getOrDefault(key, 0L)) {
                modelNamesCache.put(
                        key,
                        new CachedModels(
                                models,
                                loadedAt,
                                loadedAt + modelCacheTtlNanos,
                                loadedAt
                        )
                );
            }
        }
    }

    private List<AcpModelInfo> probeModels(String codingAgent) {
        if ("api".equalsIgnoreCase(applicationRole.trim())) {
            throw RunModelException.catalogUnavailable();
        }
        try {
            return probe.probeModels(codingAgent);
        } catch (IllegalStateException failure) {
            throw RunModelException.catalogUnavailable();
        }
    }

    private List<AcpModelInfo> awaitProbe(CompletableFuture<List<AcpModelInfo>> probe) {
        try {
            return probe.join();
        } catch (CompletionException ex) {
            if (ex.getCause() instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw ex;
        }
    }
}
