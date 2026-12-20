package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;

import java.util.List;

public interface RunPrMergeTransitions {
    boolean observeOwnedMerge(RunWork work, List<RunPrStateView> observations);
}
