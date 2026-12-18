package ru.hgd.sdlc.domain.execution;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

class RunStatusClassificationTest {
    private static final Pattern LOCAL_RUN_STATUS_GROUP = Pattern.compile(
            "private\\s+static\\s+final\\s+[^;=]*RunStatus[^;=]*STATUSES"
    );

    @Test
    void canonicalStatusGroupsAreExplicitAndConsistent() {
        List<RunStatus> active = RunStatus.activeStatuses();
        List<RunStatus> terminal = RunStatus.terminalStatuses();
        List<RunStatus> parallelBlocking = RunStatus.parallelBlockingStatuses();
        List<RunStatus> scheduleOverlapBlocking = RunStatus.scheduleOverlapBlockingStatuses();
        List<RunStatus> restartRecovery = RunStatus.restartRecoveryStatuses();
        List<RunStatus> gateWait = RunStatus.gateWaitStatuses();
        List<RunStatus> workspaceBusy = RunStatus.workspaceBusyStatuses();
        List<RunStatus> failed = RunStatus.failedStatuses();

        Assertions.assertEquals(List.of(
                RunStatus.CREATED,
                RunStatus.RUNNING,
                RunStatus.QUEUED,
                RunStatus.WAITING_GATE,
                RunStatus.HUMAN_TAKEOVER,
                RunStatus.WAITING_PUBLISH,
                RunStatus.PUBLISH_FAILED,
                RunStatus.AWAITING_MERGE,
                RunStatus.WAITING_EXTERNAL_GATE,
                RunStatus.STOPPING
        ), active);
        Assertions.assertEquals(List.of(
                RunStatus.COMPLETED,
                RunStatus.FAILED,
                RunStatus.CANCELLED,
                RunStatus.CRASHED
        ), terminal);
        Assertions.assertEquals(active, parallelBlocking);
        List<RunStatus> holdingSchedule = active.stream()
                .filter(status -> status != RunStatus.PUBLISH_FAILED)
                .toList();
        Assertions.assertEquals(holdingSchedule, scheduleOverlapBlocking);
        Assertions.assertEquals(holdingSchedule, RunStatus.parallelBlockingStatuses(RunLaunchSource.SCHEDULE));
        Assertions.assertEquals(active, RunStatus.parallelBlockingStatuses(RunLaunchSource.PRODUCT_UI));
        Assertions.assertEquals(active, RunStatus.parallelBlockingStatuses(RunLaunchSource.RUN_CONSOLE));
        Assertions.assertEquals(active, RunStatus.parallelBlockingStatuses(RunLaunchSource.EXTERNAL_API));
        Assertions.assertEquals(List.of(
                RunStatus.CREATED,
                RunStatus.RUNNING,
                RunStatus.QUEUED,
                RunStatus.WAITING_GATE,
                RunStatus.HUMAN_TAKEOVER,
                RunStatus.WAITING_PUBLISH
        ), restartRecovery);
        Assertions.assertEquals(List.of(RunStatus.WAITING_GATE, RunStatus.HUMAN_TAKEOVER, RunStatus.WAITING_EXTERNAL_GATE), gateWait);
        Assertions.assertEquals(List.of(RunStatus.RUNNING, RunStatus.QUEUED, RunStatus.STOPPING), workspaceBusy);
        Assertions.assertEquals(List.of(RunStatus.FAILED, RunStatus.PUBLISH_FAILED), failed);

        Assertions.assertTrue(Set.copyOf(active).containsAll(restartRecovery));
        Assertions.assertTrue(Set.copyOf(active).containsAll(gateWait));
        Assertions.assertTrue(Set.copyOf(active).containsAll(workspaceBusy));
        Assertions.assertTrue(Set.copyOf(active).containsAll(scheduleOverlapBlocking));
        assertEveryStatusClassified(active, terminal);
    }

    @Test
    void runStatusGroupsAreNotRedefinedOutsideRunStatus() throws IOException {
        var sourceRoots = new java.util.ArrayList<>(List.of(
                Path.of("standalone/src/main/java/ru/hgd/sdlc"),
                Path.of("runtime-composition/src/main/java/ru/hgd/sdlc"),
                Path.of("control-plane/src/main/java/ru/hgd/sdlc"),
                Path.of("worker/src/main/java/ru/hgd/sdlc"),
                Path.of("shared-kernel/src/main/java/ru/hgd/sdlc"),
                Path.of("event-stream/src/main/java/ru/hgd/sdlc")));
        try (Stream<Path> modules = Files.find(Path.of("modules"), 8,
                (path, attrs) -> attrs.isDirectory() && path.endsWith("src/main/java/ru/hgd/sdlc"))) {
            sourceRoots.addAll(modules.toList());
        }
        for (Path sourceRoot : sourceRoots) {
            try (Stream<Path> paths = Files.walk(sourceRoot)) {
                List<Path> offenders = paths
                        .filter(path -> path.toString().endsWith(".java"))
                        .filter(path -> !path.endsWith("RunStatus.java"))
                        .filter(RunStatusClassificationTest::containsLocalRunStatusGroup)
                        .toList();

                Assertions.assertEquals(List.of(), offenders);
            }
        }
    }

    private static void assertEveryStatusClassified(List<RunStatus> active, List<RunStatus> terminal) {
        EnumSet<RunStatus> activeSet = EnumSet.copyOf(active);
        EnumSet<RunStatus> terminalSet = EnumSet.copyOf(terminal);
        EnumSet<RunStatus> intersection = EnumSet.copyOf(activeSet);
        intersection.retainAll(terminalSet);
        Assertions.assertTrue(intersection.isEmpty(), "active and terminal statuses must not overlap");

        EnumSet<RunStatus> classified = EnumSet.copyOf(activeSet);
        classified.addAll(terminalSet);
        Assertions.assertEquals(EnumSet.allOf(RunStatus.class), classified);
    }

    private static boolean containsLocalRunStatusGroup(Path path) {
        try {
            return LOCAL_RUN_STATUS_GROUP.matcher(Files.readString(path)).find();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read source file: " + path, ex);
        }
    }
}
