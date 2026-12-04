package ru.hgd.sdlc.worker.application.port.out;

import java.util.UUID;
import ru.hgd.sdlc.worker.domain.GateReview;
import ru.hgd.sdlc.worker.domain.GateReview.Start;
import ru.hgd.sdlc.worker.domain.GateReview.Vote;

public interface GateReviewRepositoryPort {
    GateReview view(UUID gate);

    GateReview get(UUID gate, boolean lock);

    void open(UUID id, UUID gate, Start start);

    void vote(UUID cycle, Vote vote);

    void finish(UUID cycle, boolean matched);

    void cancel(UUID gate);
}
