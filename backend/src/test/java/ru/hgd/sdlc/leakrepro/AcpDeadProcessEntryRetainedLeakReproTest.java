package ru.hgd.sdlc.leakrepro;

import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpRunProcess;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Репро + фикс (wf_68069663 #3): мёртвый ACP-процесс гейт-wait рана невидим для свипа и не удаляется.
 *
 * <p>Лик: ран паркуется в human gate ({@code WAITING_GATE}), а его ACP-процесс тем временем умирает
 * (крэш/OOM-kill агента). Единственный штатный уборщик {@code AcpProcessSweeper.sweepIdleGateProcesses()}
 * итерировал {@code processManager.liveProcesses()}, который фильтрует по {@code process().isAlive()} —
 * мёртвая запись рана в гейт-wait была для свипа невидима. {@code stop()} же вызывается только на
 * терминальных переходах рана. Итог: пока ран висит в гейте, его запись навсегда остаётся в
 * {@code AcpProcessManager.processes} ({@code ConcurrentHashMap<UUID, AcpRunProcess>}) — прямая утечка
 * памяти на весь uptime бэкенда.
 *
 * <p>Фикс: свип итерирует полное множество {@code trackedProcesses()} — живые записи проходят прежнюю
 * idle-логику (IDLE + просроченный lastSeenAt + гейт-wait ран → {@code suspendIdle()}), а мёртвые записи
 * гейт-wait ранов собираются немедленно через {@code AcpProcessManager.collectDeadGateWaitProcess()}:
 * тот же контракт удаления, что и у idle-пути ({@code removeAndDestroy}: destroy + персист + маркер),
 * но без {@code AcpSlotFreedEvent} — мёртвый процесс не занимал live-слот. Записи мёртвых процессов
 * RUNNING-ранов свип не трогает: их собирает EOF-путь рана (терминальный переход → {@code stop()}).
 *
 * <p>Тест пинит фикс: после ОДНОГО прохода свипа мёртвая запись гейт-wait рана удалена из карты
 * {@code processes}, по строке рана заперсистен {@code SUSPENDED} + {@code pid=null}, соединение
 * закрыто (destroy). Контрольная живая запись другого гейт-wait рана тем же проходом собрана обычным
 * idle-путём — т.е. прежняя семантика живых записей не изменилась.
 */
class AcpDeadProcessEntryRetainedLeakReproTest {
    @TempDir
    Path tempDir;

    private AcpProcessManager manager;

    @AfterEach
    void clearProcessesMap() throws Exception {
        // Менеджер здесь — обычный инстанс, но подчистим карту, чтобы ничего не утекло в другие тесты.
        if (manager != null) {
            processesMap(manager).clear();
        }
    }

    @Test
    @Timeout(15)
    void deadGateWaitEntryIsCollectedBySweepWhileLiveControlStillSweptByIdlePath() throws Exception {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ObjectMapper objectMapper = new ObjectMapper();
        manager = new AcpProcessManager(
                settingsService,
                runWorkspacePaths,
                runRepository,
                objectMapper,
                event -> {
                },
                new AcpProcessLauncher(settingsService, objectMapper, AgentTemplateLoaderTestSupport.fromApplicationConfig())
        );

        // Мёртвый процесс лика: настоящий OS-процесс, который уже завершился (isAlive()==false без моков).
        Process deadProcess = new ProcessBuilder("sleep", "0").start();
        Assertions.assertTrue(deadProcess.waitFor(5, TimeUnit.SECONDS), "trivial process must exit promptly");
        Assertions.assertFalse(deadProcess.isAlive(), "backing OS process must already be dead");

        UUID leakedRunId = UUID.randomUUID();
        AcpClientSideConnection deadConnection = Mockito.mock(AcpClientSideConnection.class);
        putProcess(manager, new AcpRunProcess(
                leakedRunId,
                "qwen",
                "qwen --acp",
                deadProcess,
                deadConnection,
                tempDir.resolve("leaked-run"),
                Instant.EPOCH,
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.EPOCH)
        ));
        RunEntity gateWaitingRun = RunEntity.builder()
                .id(leakedRunId)
                .status(RunStatus.WAITING_GATE)
                .acpProcessPid(deadProcess.pid())
                .acpProcessStatus(AcpProcessStatus.IDLE)
                .build();

        // Контроль: живой процесс другого гейт-wait рана с тем же просроченным lastSeenAt —
        // свип обязан собрать его обычным idle-путем, доказывая, что фикс не сломал прежнюю логику.
        UUID controlRunId = UUID.randomUUID();
        Process controlProcess = Mockito.mock(Process.class);
        ProcessHandle controlParent = Mockito.mock(ProcessHandle.class);
        AcpClientSideConnection controlConnection = Mockito.mock(AcpClientSideConnection.class);
        stubTrackedProcess(controlProcess, controlParent, 4242L);
        putProcess(manager, new AcpRunProcess(
                controlRunId,
                "qwen",
                "qwen --acp",
                controlProcess,
                controlConnection,
                tempDir.resolve("control-run"),
                Instant.EPOCH,
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.EPOCH)
        ));
        RunEntity controlRun = RunEntity.builder()
                .id(controlRunId)
                .status(RunStatus.WAITING_GATE)
                .acpProcessPid(4242L)
                .acpProcessStatus(AcpProcessStatus.IDLE)
                .build();

        Mockito.when(settingsService.getAcpGateIdleTimeoutSeconds()).thenReturn(30);
        Mockito.when(runRepository.findById(leakedRunId)).thenReturn(Optional.of(gateWaitingRun));
        Mockito.when(runRepository.findById(controlRunId)).thenReturn(Optional.of(controlRun));

        AcpProcessSweeper sweeper = new AcpProcessSweeper(manager, runRepository, settingsService);

        // (1) Первопричина лика осталась задокументированной: liveProcesses() не отдаёт мёртвую
        // запись — поэтому фикс расширил вход свипа до trackedProcesses(), а не liveProcesses().
        List<AcpRunProcess> visibleToSweep = liveProcesses(manager);
        Assertions.assertTrue(
                visibleToSweep.stream().noneMatch(process -> process.runId().equals(leakedRunId)),
                "dead entry must be invisible to liveProcesses() — the reason the sweep needs trackedProcesses()"
        );
        Assertions.assertEquals(1, visibleToSweep.size(), "only the live control entry is visible to liveProcesses()");

        // (2) Полный проход свипа: мёртвая запись не требует idle-таймаута и собирается сразу.
        sweepIdleGateProcesses(sweeper);

        // (3) ФИКС: мёртвая запись гейт-wait рана удалена из processes одним проходом свипа,
        // удаление зеркалит idle-путь: destroy (закрытие соединения) + персист SUSPENDED/pid=null.
        ConcurrentHashMap<UUID, AcpRunProcess> processes = processesMap(manager);
        Assertions.assertFalse(
                processes.containsKey(leakedRunId),
                "FIX: dead entry of a WAITING_GATE run must be collected by a single sweep pass"
        );
        Assertions.assertEquals(AcpProcessStatus.SUSPENDED, gateWaitingRun.getAcpProcessStatus());
        Assertions.assertNull(gateWaitingRun.getAcpProcessPid());
        Mockito.verify(deadConnection).close();
        Mockito.verify(runRepository).save(gateWaitingRun);

        // (4) Контроль: живая гейт-wait запись тем же проходом собрана idle-путём (suspendIdle).
        Assertions.assertFalse(processes.containsKey(controlRunId), "live control entry must be swept away");
        Assertions.assertEquals(AcpProcessStatus.SUSPENDED, controlRun.getAcpProcessStatus());
        Mockito.verify(controlConnection).close();
        Mockito.verify(runRepository).save(controlRun);
    }

    private void stubTrackedProcess(Process process, ProcessHandle parent, long pid) {
        Mockito.when(process.isAlive()).thenReturn(true);
        Mockito.when(process.pid()).thenReturn(pid);
        Mockito.when(process.toHandle()).thenReturn(parent);
        Mockito.when(parent.pid()).thenReturn(pid);
        Mockito.when(parent.descendants()).thenReturn(Stream.empty());
        Mockito.when(parent.isAlive()).thenReturn(true, false);
    }

    @SuppressWarnings("unchecked")
    private static ConcurrentHashMap<UUID, AcpRunProcess> processesMap(AcpProcessManager target) throws Exception {
        Field field = AcpProcessManager.class.getDeclaredField("processes");
        field.setAccessible(true);
        return (ConcurrentHashMap<UUID, AcpRunProcess>) field.get(target);
    }

    private static void putProcess(AcpProcessManager target, AcpRunProcess process) throws Exception {
        processesMap(target).put(process.runId(), process);
    }

    @SuppressWarnings("unchecked")
    private static List<AcpRunProcess> liveProcesses(AcpProcessManager target) throws Exception {
        Method method = AcpProcessManager.class.getDeclaredMethod("liveProcesses");
        method.setAccessible(true);
        return (List<AcpRunProcess>) method.invoke(target);
    }

    private static void sweepIdleGateProcesses(AcpProcessSweeper sweeper) throws Exception {
        Method method = AcpProcessSweeper.class.getDeclaredMethod("sweepIdleGateProcesses");
        method.setAccessible(true);
        method.invoke(sweeper);
    }
}
