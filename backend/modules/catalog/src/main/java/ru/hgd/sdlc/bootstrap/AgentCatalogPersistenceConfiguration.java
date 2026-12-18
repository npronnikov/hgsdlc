package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.boot.jdbc.DatabaseDriver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.catalog.skill.SkillFileJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.skill.SkillJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.skill.SkillRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.catalog.skill.TagJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.subagent.SubagentJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.subagent.SubagentRepositoryImpl;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;

@Configuration(proxyBeanMethods = false)
@Import(SkillPackageService.class)
public class AgentCatalogPersistenceConfiguration {
    @Bean
    public CatalogTextLength catalogTextLength(JdbcConnectionDetails connectionDetails) {
        return DatabaseDriver.fromJdbcUrl(connectionDetails.getJdbcUrl()) == DatabaseDriver.H2
                ? CatalogTextLength.UTF16_UNITS : CatalogTextLength.CODE_POINTS;
    }

    @Bean
    public SkillRepository skillRepository(
            SkillJpaRepository skillRepository,
            SkillFileJpaRepository skillFileRepository,
            TagJpaRepository tagRepository
    ) {
        return new SkillRepositoryImpl(skillRepository, skillFileRepository, tagRepository);
    }

    @Bean
    public SubagentRepository subagentRepository(
            SubagentJpaRepository subagentRepository,
            TagJpaRepository tagRepository
    ) {
        return new SubagentRepositoryImpl(subagentRepository, tagRepository);
    }
}
