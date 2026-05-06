package ru.hgd.sdlc.application.dashboard.port.in;

import ru.hgd.sdlc.application.dashboard.OverviewService;
import ru.hgd.sdlc.domain.auth.User;

public interface OverviewQueryUseCase {
    OverviewService.OverviewData getOverview(User user);
}
