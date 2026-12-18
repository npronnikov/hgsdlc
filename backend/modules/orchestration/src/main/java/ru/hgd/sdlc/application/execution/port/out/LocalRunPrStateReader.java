package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.RunPrStateView;

import java.util.List;
import java.util.UUID;

public interface LocalRunPrStateReader {
    List<RunPrStateView> fetchPrStates(UUID runId);
}
