package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.PropertySource;
import ru.hgd.sdlc.application.publication.BitbucketCloudScmApiClient;
import ru.hgd.sdlc.application.publication.BitbucketScmApiClient;
import ru.hgd.sdlc.application.publication.GitVerseScmApiClient;
import ru.hgd.sdlc.application.publication.GithubScmApiClient;
import ru.hgd.sdlc.application.publication.GitlabScmApiClient;
import ru.hgd.sdlc.application.publication.ScmApiClientRouter;
import ru.hgd.sdlc.application.publication.ScmProviderProperties;
import ru.hgd.sdlc.application.publication.SourceControlScmApiClient;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;

@Configuration(proxyBeanMethods = false)
@PropertySource("classpath:scm-defaults.properties")
@Import({ScmProviderConfigReader.class, ScmApiClientRouter.class, ScmProviderProperties.class,
        BitbucketCloudScmApiClient.class, BitbucketScmApiClient.class, GitVerseScmApiClient.class,
        GithubScmApiClient.class, GitlabScmApiClient.class, SourceControlScmApiClient.class})
public class ScmReadConfiguration {
}
