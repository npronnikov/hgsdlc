package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.util.HashSet;
import java.util.List;

/** Identity of a PR in the run's current publication group. */
public record RunPrObservationIdentity(String alias, String prUrl, Integer prNumber) {
    public static boolean matches(List<RunRepositoryEntity> repositories, List<RunPrStateView> observations) {
        return matchesIdentities(repositories.stream()
                .filter(repository -> repository.getPrStatus() != RunPublishStatus.SKIPPED)
                .map(repository -> new RunPrObservationIdentity(repository.getAlias(), repository.getPrUrl(), repository.getPrNumber()))
                .toList(), observations);
    }

    public static boolean matchesIdentities(List<RunPrObservationIdentity> identities, List<RunPrStateView> observations) {
        if (identities.size() != observations.size()) return false;
        var observed = new HashSet<RunPrObservationIdentity>();
        for (RunPrStateView state : observations) {
            observed.add(new RunPrObservationIdentity(state.alias(), state.prUrl(), state.prNumber()));
        }
        return observed.size() == identities.size() && observed.equals(new HashSet<>(identities));
    }

    public static List<RunPrStateView> unavailable(List<RunRepositoryEntity> repositories) {
        return repositories.stream()
                .filter(repository -> repository.getPrStatus() != RunPublishStatus.SKIPPED)
                .map(RunPrObservationIdentity::unavailable)
                .toList();
    }

    public static RunPrStateView unavailable(RunRepositoryEntity repository) {
        return new RunPrStateView(repository.getAlias(), repository.getPrUrl(), repository.getPrNumber(),
                null, null, null, true);
    }
}
