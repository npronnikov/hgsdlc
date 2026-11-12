package ru.hgd.sdlc.adapters.rest.productpipeline;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowSummaryResponse;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.WorkflowRestMapper;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.service.FlowEnvironmentService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;

@RestController
@RequestMapping("/api/product-pipeline")
public class ProductPipelineFlowController {
    private final FlowQueryUseCase flowQueryUseCase;
    private final FlowYamlParser flowYamlParser;
    private final WorkflowRestMapper mapper;
    private final SettingsService settingsService;
    private final FlowEnvironmentService flowEnvironmentService;

    public ProductPipelineFlowController(
            FlowQueryUseCase flowQueryUseCase,
            FlowYamlParser flowYamlParser,
            WorkflowRestMapper mapper,
            SettingsService settingsService,
            FlowEnvironmentService flowEnvironmentService
    ) {
        this.flowQueryUseCase = flowQueryUseCase;
        this.flowYamlParser = flowYamlParser;
        this.mapper = mapper;
        this.settingsService = settingsService;
        this.flowEnvironmentService = flowEnvironmentService;
    }

    @GetMapping("/flows")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR','PRODUCT_OWNER')")
    public List<FlowSummaryResponse> launchableFlows() {
        String runtimeAgent = TextUtil.normalize(settingsService.getRuntimeSettings().codingAgent());
        return flowQueryUseCase.listLatest().stream()
                .filter((version) -> isLaunchable(version, runtimeAgent))
                .map((version) -> mapper.toFlowSummaryResponse(version, flowYamlParser))
                .toList();
    }

    private boolean isLaunchable(FlowVersion version, String runtimeAgent) {
        if (version.getStatus() != FlowStatus.PUBLISHED) {
            return false;
        }
        if (version.getLifecycleStatus() != null && version.getLifecycleStatus() != FlowLifecycleStatus.ACTIVE) {
            return false;
        }
        if (!TextUtil.normalize(version.getCodingAgent()).equals(runtimeAgent)) {
            return false;
        }
        FlowModel model;
        try {
            model = flowYamlParser.parse(version.getFlowYaml());
        } catch (RuntimeException ex) {
            return false;
        }
        return !model.isMultirepositoryEnabled() && flowEnvironmentService.collectRequiredEnvVars(model).isEmpty();
    }
}
