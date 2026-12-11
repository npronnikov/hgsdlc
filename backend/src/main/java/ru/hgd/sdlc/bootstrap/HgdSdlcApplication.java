package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.http.ApiResponseBodyAdvice;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.application.auth.ApiKeyService;
import ru.hgd.sdlc.application.auth.AuthService;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.application.benchmark.BenchGatePolicyService;

@SpringBootApplication
@ComponentScan(basePackages = "ru.hgd.sdlc", excludeFilters = {
        @ComponentScan.Filter(type = FilterType.CUSTOM,
                classes = {TypeExcludeFilter.class, AutoConfigurationExcludeFilter.class, ApplicationRoleComponentFilter.class}),
        @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
                classes = {
                        CoreModuleConfiguration.class, CorePersistenceConfiguration.class, WorkerSchemaRuntimeConfiguration.class,
                        SecurityConfig.class, OidcAuthConfig.class, AuthService.class, ApiKeyService.class,
                        OidcUserResolver.class, BenchGatePolicyService.class, GlobalExceptionHandler.class, ApiResponseBodyAdvice.class
                })
})
@Import(CoreModuleConfiguration.class)
public class HgdSdlcApplication {
    public static void main(String[] args) {
        var arguments = new DefaultApplicationArguments(args);
        if (WorkerSchemaMigration.requested(arguments)) {
            WorkerSchemaMigration.run(arguments);
            return;
        }
        SpringApplication.run(HgdSdlcApplication.class, args);
    }
}
