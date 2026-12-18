package ru.hgd.sdlc.application.dashboard.port.in;

import ru.hgd.sdlc.application.dashboard.result.OverviewResult;

public interface OverviewQueryUseCase {
    OverviewResult getOverview(OverviewActor actor);
}
