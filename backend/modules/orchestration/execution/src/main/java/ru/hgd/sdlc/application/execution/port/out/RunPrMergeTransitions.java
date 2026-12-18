package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.RunWork;

import java.util.List;

public interface RunPrMergeTransitions {
    boolean completeOwnedMerge(RunWork work, int totalRepositories);

    boolean rejectOwnedMerge(RunWork work, List<String> rejectedAliases, int totalRepositories);
}
