package ru.hgd.sdlc.application.dashboard.port.in;

import ru.hgd.sdlc.application.dashboard.result.OverviewResult;
import ru.hgd.sdlc.domain.auth.User;

public interface OverviewQueryUseCase {
    OverviewResult getOverview(User user);
}
