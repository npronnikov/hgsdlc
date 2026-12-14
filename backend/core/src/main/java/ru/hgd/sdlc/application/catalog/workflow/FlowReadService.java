package ru.hgd.sdlc.application.catalog.workflow;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.query.FlowCatalogQuery;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowCatalogPage;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.InstantUuidCursor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class FlowReadService {
    private final WorkflowRepository repository;

    @Transactional(readOnly = true)
    public List<FlowVersion> listLatest() {
        List<FlowVersion> all = repository.findAllByOrderBySavedAtDesc();
        Map<String, FlowVersion> latestPublished = new LinkedHashMap<>();
        Map<String, FlowVersion> latestDraft = new LinkedHashMap<>();
        for (FlowVersion version : all) {
            if (version.getStatus() == FlowStatus.PUBLISHED) {
                latestPublished.putIfAbsent(version.getFlowId(), version);
            } else {
                latestDraft.putIfAbsent(version.getFlowId(), version);
            }
        }
        Map<String, FlowVersion> latestByFlow = new LinkedHashMap<>();
        for (FlowVersion version : all) {
            if (latestByFlow.containsKey(version.getFlowId())) {
                continue;
            }
            FlowVersion published = latestPublished.get(version.getFlowId());
            latestByFlow.put(version.getFlowId(), published != null ? published : latestDraft.get(version.getFlowId()));
        }
        return new ArrayList<>(latestByFlow.values());
    }

    @Transactional(readOnly = true)
    public FlowCatalogPage queryLatestForCatalog(FlowCatalogQuery query) {
        int effectiveLimit = clampLimit(query.limit());
        InstantUuidCursor.Parsed parsedCursor = InstantUuidCursor.decode(query.cursor(), "cursor");
        List<FlowVersion> rows = repository.queryLatestForCatalog(
                normalizeFilter(query.search()),
                normalizeAgentFilter(query.codingAgent()),
                normalizeFilter(query.teamCode()),
                normalizeFilter(query.scope()),
                normalizeFilter(query.platformCode()),
                normalizeKindFilter(query.flowKind()),
                normalizeFilter(query.riskLevel()),
                normalizeEnumFilter(query.lifecycleStatus()),
                normalizeFilter(query.tag()),
                normalizeEnumFilter(query.status()),
                normalizeFilter(query.version()),
                query.hasDescription(),
                parsedCursor == null ? null : parsedCursor.savedAt(),
                parsedCursor == null ? null : parsedCursor.id(),
                effectiveLimit + 1
        );
        boolean hasMore = rows.size() > effectiveLimit;
        List<FlowVersion> page = hasMore ? rows.subList(0, effectiveLimit) : rows;
        String nextCursor = null;
        if (hasMore && !page.isEmpty()) {
            FlowVersion last = page.get(page.size() - 1);
            nextCursor = InstantUuidCursor.encode(last.getSavedAt(), last.getId());
        }
        return new FlowCatalogPage(page, nextCursor, hasMore);
    }

    @Transactional(readOnly = true)
    public FlowVersion getLatest(String flowId) {
        return repository.findFirstByFlowIdAndStatusOrderBySavedAtDesc(flowId, FlowStatus.PUBLISHED)
                .or(() -> repository.findFirstByFlowIdAndStatusOrderBySavedAtDesc(flowId, FlowStatus.DRAFT))
                .orElseThrow(() -> new NotFoundException("Flow not found: " + flowId));
    }

    @Transactional(readOnly = true)
    public List<FlowVersion> getVersions(String flowId) {
        List<FlowVersion> versions = repository.findByFlowIdOrderBySavedAtDesc(flowId);
        if (versions.isEmpty()) {
            throw new NotFoundException("Flow not found: " + flowId);
        }
        return versions;
    }

    @Transactional(readOnly = true)
    public FlowVersion getVersion(String flowId, String version) {
        return repository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));
    }

    private int clampLimit(Integer requestedLimit) {
        if (requestedLimit == null) {
            return 24;
        }
        return Math.min(Math.max(requestedLimit, 1), 100);
    }

    private String normalizeFilter(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }

    private String normalizeKindFilter(String value) {
        String normalized = normalizeFilter(value);
        if (normalized == null) {
            return null;
        }
        return normalized.toLowerCase().replace(' ', '-');
    }

    private String normalizeEnumFilter(String value) {
        String normalized = normalizeFilter(value);
        if (normalized == null) {
            return null;
        }
        return normalized.replace('-', '_').toUpperCase();
    }

    private String normalizeAgentFilter(String value) {
        String normalized = normalizeFilter(value);
        if (normalized == null) {
            return null;
        }
        return normalized.replace('-', '_').toLowerCase();
    }
}
