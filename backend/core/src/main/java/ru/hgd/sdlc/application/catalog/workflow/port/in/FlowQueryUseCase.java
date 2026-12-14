package ru.hgd.sdlc.application.catalog.workflow.port.in;

import ru.hgd.sdlc.application.catalog.workflow.result.FlowValidationResult;
import ru.hgd.sdlc.application.catalog.workflow.query.FlowCatalogQuery;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowCatalogPage;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.util.List;

public interface FlowQueryUseCase {
    FlowValidationResult validate(String flowYaml);

    List<FlowVersion> listLatest();

    FlowCatalogPage queryLatestForCatalog(FlowCatalogQuery query);

    FlowVersion getLatest(String flowId);

    List<FlowVersion> getVersions(String flowId);

    FlowVersion getVersion(String flowId, String version);
}
