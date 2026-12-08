package ru.hgd.sdlc.bootstrap;

import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.core.type.filter.TypeFilter;
import org.springframework.stereotype.Controller;
import ru.hgd.sdlc.application.auth.initialize.InitialAdminBootstrap;
import ru.hgd.sdlc.application.auth.initialize.SeedUserInitializer;
import ru.hgd.sdlc.application.settings.initialize.CatalogSettingsSeedInitializer;

import java.util.Set;

final class ApplicationRoleComponentFilter implements TypeFilter, EnvironmentAware {
    private static final String PUBLIC_REST_PACKAGE = "ru.hgd.sdlc.adapters.rest.";
    private static final Set<String> PUBLIC_INITIALIZERS = Set.of(
            InitialAdminBootstrap.class.getName(),
            SeedUserInitializer.class.getName(),
            CatalogSettingsSeedInitializer.class.getName());

    private ApplicationRole role;

    @Override
    public void setEnvironment(Environment environment) {
        role = ApplicationRole.read(environment);
    }

    @Override
    public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
        if (role == ApplicationRole.STANDALONE) {
            return false;
        }
        String name = reader.getClassMetadata().getClassName();
        if (name.equals(StaticFrontendController.class.getName())) {
            return true;
        }
        return role == ApplicationRole.WORKER && (PUBLIC_INITIALIZERS.contains(name)
                || (name.startsWith(PUBLIC_REST_PACKAGE)
                        && reader.getAnnotationMetadata().isAnnotated(Controller.class.getName())));
    }
}
