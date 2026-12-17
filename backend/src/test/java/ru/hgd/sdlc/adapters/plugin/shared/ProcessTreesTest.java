package ru.hgd.sdlc.adapters.plugin.shared;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class ProcessTreesTest {

    @Test
    void statStateIsZombieReadsStateAfterLastParen() {
        // /proc/<pid>/stat: "pid (comm) state ..."; comm may contain spaces/parens.
        Assertions.assertTrue(ProcessTrees.statStateIsZombie("123 (node) Z 1 1 1 0 -1 4194560"));
        Assertions.assertTrue(ProcessTrees.statStateIsZombie("123 (weird (name) here) Z 1 1"));
        Assertions.assertFalse(ProcessTrees.statStateIsZombie("456 (codex-code-mode-host) S 1 1"));
        Assertions.assertFalse(ProcessTrees.statStateIsZombie("no-state-field"));
        Assertions.assertFalse(ProcessTrees.statStateIsZombie(null));
    }
}
