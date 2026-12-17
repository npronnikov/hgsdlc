package ru.hgd.sdlc.adapters.plugin.shared;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Killing a process tree, Linux reality included. Shared by AcpProcessLauncher,
 * AcpProcessManager and DefaultProcessExecutionAdapter so the zombie guard lives
 * in exactly one place (sber/hgsdlc#117).
 */
public final class ProcessTrees {

    private ProcessTrees() {
    }

    /** Descendants deepest-first, then the root itself. */
    public static List<ProcessHandle> captureTree(ProcessHandle handle) {
        List<ProcessHandle> processTree = new ArrayList<>(handle.descendants()
                .sorted(Comparator.comparing(ProcessHandle::pid).reversed())
                .toList());
        processTree.add(handle);
        return processTree;
    }

    /**
     * SIGTERM, wait, SIGKILL, wait. Returns false if something still blocks exit
     * after the second timeout — the caller decides what that means.
     */
    public static boolean terminateAndWait(List<ProcessHandle> processTree, Duration timeout) {
        for (ProcessHandle handle : processTree) {
            if (handle.isAlive()) {
                handle.destroy();
            }
        }
        if (waitForExit(processTree, timeout)) {
            return true;
        }
        for (ProcessHandle handle : processTree) {
            if (handle.isAlive()) {
                handle.destroyForcibly();
            }
        }
        return waitForExit(processTree, timeout);
    }

    public static boolean waitForExit(List<ProcessHandle> processTree, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (processTree.stream().anyMatch(ProcessTrees::isBlockingExit)) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return false;
            }
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    // A defunct (zombie) child is already dead: only its parent can reap it, and
    // SIGKILL cannot remove it. Waiting for it would always end in
    // ACP_COMPLETION_STOP_UNCONFIRMED, leaking the capacity slot (sber/hgsdlc#117).
    public static boolean isBlockingExit(ProcessHandle handle) {
        return handle.isAlive() && !isZombie(handle);
    }

    private static boolean isZombie(ProcessHandle handle) {
        try {
            return statStateIsZombie(Files.readString(Path.of("/proc/" + handle.pid() + "/stat")));
        } catch (IOException | RuntimeException ex) {
            // No /proc (non-Linux) or the process vanished between checks: fall back
            // to isAlive() so a genuinely live process still blocks the exit wait.
            return false;
        }
    }

    // /proc/<pid>/stat: "pid (comm) state ..." — comm may contain spaces and
    // parentheses, so the state field is taken after the LAST closing paren.
    static boolean statStateIsZombie(String stat) {
        int commEnd = stat == null ? -1 : stat.lastIndexOf(')');
        return commEnd >= 0 && stat.length() > commEnd + 2 && stat.charAt(commEnd + 2) == 'Z';
    }
}
