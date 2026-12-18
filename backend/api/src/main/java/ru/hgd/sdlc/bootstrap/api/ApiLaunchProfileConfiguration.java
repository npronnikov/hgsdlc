package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.project.service.LaunchProfileDependenciesBridge;
import ru.hgd.sdlc.adapters.rest.productpipeline.ProductPipelineFlowController;
import ru.hgd.sdlc.adapters.rest.project.LaunchProfileSearchController;
import ru.hgd.sdlc.adapters.rest.project.ProductOwnerProfileRunController;
import ru.hgd.sdlc.adapters.rest.project.ProjectLaunchProfileController;
import ru.hgd.sdlc.application.project.service.ProductOwnerFlowEligibility;
import ru.hgd.sdlc.application.project.service.ProjectLaunchProfileService;

@Import({ProjectLaunchProfileController.class, LaunchProfileSearchController.class, ProductOwnerProfileRunController.class,
        ProductPipelineFlowController.class, ProjectLaunchProfileService.class, ProductOwnerFlowEligibility.class,
        LaunchProfileDependenciesBridge.class})
class ApiLaunchProfileConfiguration {
}
