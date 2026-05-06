package ru.hgd.sdlc.application.catalog.rule.port.out;

import ru.hgd.sdlc.domain.catalog.rule.RuleStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RuleRepository {
    Optional<RuleVersion> findFirstByRuleIdAndStatusOrderBySavedAtDesc(String ruleId, RuleStatus status);

    Optional<RuleVersion> findFirstByRuleIdAndVersionOrderBySavedAtDesc(String ruleId, String version);

    Optional<RuleVersion> findFirstByCanonicalNameAndStatus(String canonicalName, RuleStatus status);

    Optional<RuleVersion> findFirstByCanonicalName(String canonicalName);

    Optional<RuleVersion> findById(UUID id);

    List<RuleVersion> findByRuleIdOrderBySavedAtDesc(String ruleId);

    List<RuleVersion> findAllByOrderBySavedAtDesc();

    List<RuleVersion> queryLatestForCatalog(
            String search,
            String codingAgent,
            String status,
            String teamCode,
            String platformCode,
            String ruleKind,
            String scope,
            String lifecycleStatus,
            String tag,
            String version,
            Boolean hasDescription,
            Instant cursorSavedAt,
            UUID cursorId,
            int limit
    );

    RuleVersion save(RuleVersion ruleVersion);

    RuleVersion saveAndFlush(RuleVersion ruleVersion);

    void delete(RuleVersion ruleVersion);
}
