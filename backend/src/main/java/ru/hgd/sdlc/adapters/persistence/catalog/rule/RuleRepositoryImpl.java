package ru.hgd.sdlc.adapters.persistence.catalog.rule;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.domain.catalog.rule.RuleStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class RuleRepositoryImpl implements RuleRepository {
    private final RuleJpaRepository repository;
    public RuleRepositoryImpl(RuleJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public Optional<RuleVersion> findFirstByRuleIdAndStatusOrderBySavedAtDesc(String ruleId, RuleStatus status) {
        return repository.findFirstByRuleIdAndStatusOrderBySavedAtDesc(ruleId, status);
    }
    @Override
    public Optional<RuleVersion> findFirstByRuleIdAndVersionOrderBySavedAtDesc(String ruleId, String version) {
        return repository.findFirstByRuleIdAndVersionOrderBySavedAtDesc(ruleId, version);
    }
    @Override
    public Optional<RuleVersion> findFirstByCanonicalNameAndStatus(String canonicalName, RuleStatus status) {
        return repository.findFirstByCanonicalNameAndStatus(canonicalName, status);
    }
    @Override
    public Optional<RuleVersion> findFirstByCanonicalName(String canonicalName) {
        return repository.findFirstByCanonicalName(canonicalName);
    }
    @Override
    public Optional<RuleVersion> findById(UUID id) {
        return repository.findById(id);
    }
    @Override
    public List<RuleVersion> findByRuleIdOrderBySavedAtDesc(String ruleId) {
        return repository.findByRuleIdOrderBySavedAtDesc(ruleId);
    }
    @Override
    public List<RuleVersion> findAllByOrderBySavedAtDesc() {
        return repository.findAllByOrderBySavedAtDesc();
    }
    @Override
    public List<RuleVersion> queryLatestForCatalog(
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
    ) {
        return repository.queryLatestForCatalog(
                search,
                codingAgent,
                status,
                teamCode,
                platformCode,
                ruleKind,
                scope,
                lifecycleStatus,
                tag,
                version,
                hasDescription,
                cursorSavedAt,
                cursorId,
                limit
        );
    }
    @Override
    public RuleVersion save(RuleVersion ruleVersion) {
        return repository.save(ruleVersion);
    }
    @Override
    public RuleVersion saveAndFlush(RuleVersion ruleVersion) {
        return repository.saveAndFlush(ruleVersion);
    }
    @Override
    public void delete(RuleVersion ruleVersion) {
        repository.delete(ruleVersion);
    }
}
