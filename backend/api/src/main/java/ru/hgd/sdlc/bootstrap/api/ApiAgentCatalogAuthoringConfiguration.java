package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillController;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillRestMapper;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillTemplateController;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentController;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentRestMapper;
import ru.hgd.sdlc.adapters.rest.publication.PublicationController;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.SkillService;
import ru.hgd.sdlc.application.catalog.skill.SkillTemplateService;
import ru.hgd.sdlc.application.catalog.subagent.SubagentService;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.publication.PublicationTxService;
import ru.hgd.sdlc.application.settings.CatalogScmProviderResolver;
import ru.hgd.sdlc.application.shared.content.MarkdownFrontmatterParser;

@Configuration(proxyBeanMethods = false)
@Import({PublicationController.class, PublicationService.class, PublicationTxService.class, CatalogScmProviderResolver.class,
        SkillController.class, SkillRestMapper.class, SkillTemplateController.class, SkillTemplateService.class,
        SkillService.class, SkillPackageService.class, MarkdownFrontmatterParser.class,
        SubagentController.class, SubagentRestMapper.class, SubagentService.class})
class ApiAgentCatalogAuthoringConfiguration {
}
