package ru.hgd.sdlc.application.settings;

import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.util.Map;

public final class AgentTemplateLoaderTestSupport {
    private AgentTemplateLoaderTestSupport() {
    }

    public static AgentTemplateLoader fromApplicationConfig() {
        return fromApplicationConfig(Map.of());
    }

    public static AgentTemplateLoader fromApplicationConfig(Map<String, Object> overrides) {
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("overrides", overrides));
        try {
            new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))
                    .forEach(source -> environment.getPropertySources().addLast(source));
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load application.yml", ex);
        }
        CodingAgentCatalogProperties properties = new CodingAgentCatalogProperties();
        Binder.get(environment).bind("runtime", Bindable.ofInstance(properties));
        return new AgentTemplateLoader(properties);
    }
}
