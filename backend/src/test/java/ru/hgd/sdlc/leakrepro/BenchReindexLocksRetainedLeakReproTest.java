package ru.hgd.sdlc.leakrepro;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.benchmark.BenchTaskService;
import ru.hgd.sdlc.application.benchmark.port.out.BenchSuiteRepository;
import ru.hgd.sdlc.application.benchmark.port.out.BenchTaskRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Репро + фикс (wf_68069663 #9): статическая карта REINDEX_LOCKS → полосатые локи фиксированного размера.
 *
 * <p>ЛИК (как было): {@code static final ConcurrentMap<UUID,Object> REINDEX_LOCKS} в BenchTaskService
 * росла по одному монитору на каждый проиндексированный проект ({@code reindex()} делал
 * {@code computeIfAbsent(projectId, ...)}), пути удаления не было ни по завершении reindex, ни при
 * удалении проекта. Будучи статической, карта переживала пересоздание Spring-контекста — неограниченная
 * static-карта долгоживущего процесса, классический медленный мемори-лик.</p>
 *
 * <p>ФИКС (как стало): карта заменена статическим массивом из 64 предвыделенных мониторов; полоса
 * выбирается как {@code floorMod(projectId.hashCode(), 64)}. Один и тот же проект всегда попадает
 * на одну полосу → взаимное исключение (антидубль project_id+task_key) сохранено, в том числе через
 * пересоздание контекста; разные проекты изредка делят полосу — лишь избыточная сериализация;
 * память константна при любом числе проектов и их удалений.</p>
 *
 * <p>Тесты пиннят фикс (без ФС — WorkspacePort/репозитории замоканы, каталог «пустой»):
 * (1) 30 проектов переиндексируются до конца, а число полос остаётся 64, массив не пересоздаётся;
 * (2) параллельные reindex одного проекта сериализуются — max-конкурентность равна 1;
 * (3) поля REINDEX_LOCKS больше не существует. Гигиена: после фикса удаляемое статическое
 * состояние отсутствует — {@code @AfterEach} проверяет, что тесты не мутировали массив полос.</p>
 */
class BenchReindexLocksRetainedLeakReproTest {

    private static final int PROJECT_COUNT = 30;
    private static final int EXPECTED_LOCK_STRIPE_COUNT = 64;

    private final BenchTaskRepository taskRepository = Mockito.mock(BenchTaskRepository.class);
    private final BenchSuiteRepository suiteRepository = Mockito.mock(BenchSuiteRepository.class);
    private final ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
    private final WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
    private final ClockPort clockPort = Mockito.mock(ClockPort.class);

    @AfterEach
    void stripesRemainUntouched() {
        // Гигиена статического состояния: после фикса удаляемой статики нет (полосы — пустые
        // мониторы без per-key данных), проверяем, что тесты не изменили массив полос.
        Assertions.assertEquals(EXPECTED_LOCK_STRIPE_COUNT, lockStripes().length,
                "статический массив полос обязан оставаться длиной " + EXPECTED_LOCK_STRIPE_COUNT);
    }

    /** ФИКС: 30 проектов переиндексируются успешно, число полос не растёт и не пересоздаётся. */
    @Test
    void reindexProjectsKeepsStripeArrayConstant() throws Exception {
        BenchTaskService service = newServiceWithCheapStubs();
        Object[] stripes = lockStripes();
        Assertions.assertEquals(EXPECTED_LOCK_STRIPE_COUNT, stripes.length, "фиксированное число полос");

        for (int index = 0; index < PROJECT_COUNT; index++) {
            UUID projectId = UUID.randomUUID();
            ru.hgd.sdlc.application.benchmark.IndexReport report =
                    service.reindex(projectId, Path.of("/bench/tasks-" + projectId));
            Assertions.assertEquals(0, report.indexed(), "пустой каталог не должен индексировать задачи");
        }
        Mockito.verify(workspacePort, Mockito.times(PROJECT_COUNT))
                .listDirectChildren(Mockito.any(Path.class));

        Assertions.assertSame(stripes, lockStripes(), "массив полос не пересоздаётся");
        Assertions.assertEquals(EXPECTED_LOCK_STRIPE_COUNT, lockStripes().length,
                PROJECT_COUNT + " проектов не растят число полос — per-key static-состояния больше нет");
    }

    /** ФИКС: параллельные reindex одного проекта сериализуются на общей полосе. */
    @Test
    void concurrentReindexOfSameProjectSerializes() throws Exception {
        // Проба конкурентности в критической секции: listDirectChildren вызывается уже под локом.
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger maxInside = new AtomicInteger();
        Mockito.when(workspacePort.listDirectChildren(Mockito.any(Path.class))).thenAnswer(inv -> {
            maxInside.accumulateAndGet(inside.incrementAndGet(), Math::max);
            Thread.sleep(50); // окно для гонки: без лока оба потока оказались бы внутри одновременно
            inside.decrementAndGet();
            return List.of();
        });
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-09-24T00:00:00Z"));
        Mockito.when(taskRepository.saveAll(Mockito.any())).thenReturn(List.of());
        Mockito.when(suiteRepository.findTaskIdsReferencedByCells()).thenReturn(Set.of());
        Mockito.when(taskRepository.findByProjectId(Mockito.any(UUID.class))).thenReturn(List.of());

        BenchTaskService service = new BenchTaskService(
                taskRepository, suiteRepository, projectRepository, workspacePort, clockPort);
        UUID projectId = UUID.randomUUID();

        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<ru.hgd.sdlc.application.benchmark.IndexReport>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> service.reindex(projectId, Path.of("/bench/tasks"))));
            }
            for (Future<ru.hgd.sdlc.application.benchmark.IndexReport> future : futures) {
                Assertions.assertEquals(0, future.get(10, TimeUnit.SECONDS).indexed(),
                        "reindex каждого потока завершается успешно");
            }
        } finally {
            pool.shutdownNow();
        }

        Assertions.assertEquals(1, maxInside.get(),
                "reindex одного проекта обязан сериализоваться (max-конкурентность 1)");
    }

    /** ФИКС (структура): статической пер-проектной карты REINDEX_LOCKS больше не существует. */
    @Test
    void staticPerProjectLockMapNoLongerExists() {
        Assertions.assertThrows(NoSuchFieldException.class,
                () -> BenchTaskService.class.getDeclaredField("REINDEX_LOCKS"),
                "static-карта REINDEX_LOCKS должна быть удалена (источник утечки)");
        Assertions.assertEquals(EXPECTED_LOCK_STRIPE_COUNT, lockStripes().length,
                "вместо карты — фиксированный массив полос");
    }

    /** reindex выполняется до конца дёшево: пустой каталог, пустые репозитории, ФС полностью замокана. */
    private BenchTaskService newServiceWithCheapStubs() throws java.io.IOException {
        Mockito.when(workspacePort.listDirectChildren(Mockito.any(Path.class))).thenReturn(List.of());
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-09-24T00:00:00Z"));
        Mockito.when(taskRepository.saveAll(Mockito.any())).thenReturn(List.of());
        Mockito.when(suiteRepository.findTaskIdsReferencedByCells()).thenReturn(Set.of());
        Mockito.when(taskRepository.findByProjectId(Mockito.any(UUID.class))).thenReturn(List.of());
        return new BenchTaskService(
                taskRepository, suiteRepository, projectRepository, workspacePort, clockPort);
    }

    private static Object[] lockStripes() {
        try {
            Field field = BenchTaskService.class.getDeclaredField("REINDEX_LOCK_STRIPES");
            field.setAccessible(true);
            return (Object[]) field.get(null);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("REINDEX_LOCK_STRIPES is not reflectively readable", ex);
        }
    }
}
