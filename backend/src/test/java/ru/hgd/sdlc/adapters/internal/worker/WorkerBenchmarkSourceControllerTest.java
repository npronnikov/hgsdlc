package ru.hgd.sdlc.adapters.internal.worker;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceInspector;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceHealth;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkerBenchmarkSourceControllerTest {
    private static final String PATH = "/internal/worker/runs/{runId}/benchmark-source";
    private final UUID runId = UUID.randomUUID();
    private final UUID incarnation = UUID.randomUUID();
    private final User actor = User.builder().username("benchmark-reviewer").enabled(true).build();

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsInvalidVersionsAndUnsafeAliasesBeforeLookingUpTheOwner() throws Exception {
        authenticate("ROLE_ADMIN");
        try (var context = open("worker", true)) {
            var mvc = MockMvcBuilders.webAppContextSetup(context).build();
            mvc.perform(post(PATH, runId).contentType(MediaType.APPLICATION_JSON).content("""
                    {"worker_id":"worker-0","incarnation_id":"%s","aliases":["api"]}
                    """.formatted(incarnation))).andExpect(status().isBadRequest());
            mvc.perform(post(PATH, runId).contentType(MediaType.APPLICATION_JSON).content("""
                    {"worker_id":"worker-0","incarnation_id":"%s","source_version":0,"aliases":["bad/name"]}
                    """.formatted(incarnation))).andExpect(status().isBadRequest());
            mvc.perform(post(PATH, runId).contentType(MediaType.APPLICATION_JSON).content(
                    validBody().replace("\"source_version\":0", "\"source_version\":0.5")))
                    .andExpect(status().isBadRequest());
            verifyNoInteractions(context.getBean(WorkerRunAccess.class), context.getBean(BenchmarkSourceInspector.class));
        }
    }

    @Test
    void staleOwnerReturnsRoutingReceiptBeforeInspectingTheSource() throws Exception {
        authenticate("ROLE_FLOW_CONFIGURATOR");
        try (var context = open("worker", true)) {
            MockMvcBuilders.webAppContextSetup(context).build().perform(post(PATH, runId)
                            .contentType(MediaType.APPLICATION_JSON).content(validBody()))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE));
            verify(context.getBean(WorkerRunAccess.class)).findOwnedRun(runId, "worker-0", incarnation, actor);
            verifyNoInteractions(context.getBean(BenchmarkSourceInspector.class));
        }
    }

    @Test
    void inspectsExactOwnerAndSourceVersionWithTheAuthenticatedActor() throws Exception {
        authenticate("ROLE_ADMIN");
        try (var context = open("worker", true)) {
            var identity = new Identity("worker-0", incarnation);
            when(context.getBean(WorkerRunAccess.class).findOwnedRun(runId, "worker-0", incarnation, actor))
                    .thenReturn(Optional.of(new OwnedRun(
                            new RunWork(runId, identity.workerId(), incarnation, 0, "done", null), RunStatus.COMPLETED)));
            var sources = context.getBean(BenchmarkSourceInspector.class);
            when(sources.inspectOwnedSource(runId, identity, 0, List.of("api"), actor))
                    .thenReturn(new BenchmarkSourceHealth(Instant.EPOCH, "HEALTHY", null, Map.of()));

            MockMvcBuilders.webAppContextSetup(context).build().perform(post(PATH, runId)
                            .contentType(MediaType.APPLICATION_JSON).content(validBody()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("HEALTHY"));
            verify(sources).inspectOwnedSource(runId, identity, 0, List.of("api"), actor);
        }
    }

    @Test
    void rejectsNonBenchmarkRoleBeforeCheckingOwnership() throws Exception {
        authenticate("ROLE_USER");
        try (var context = open("worker", true)) {
            MockMvcBuilders.webAppContextSetup(context).build().perform(post(PATH, runId)
                            .contentType(MediaType.APPLICATION_JSON).content(validBody()))
                    .andExpect(status().isForbidden());
            verifyNoInteractions(context.getBean(WorkerRunAccess.class), context.getBean(BenchmarkSourceInspector.class));
        }
    }

    @Test
    void routeIsAbsentOutsideTheWorkerSchemaV2Role() throws Exception {
        authenticate("ROLE_ADMIN");
        for (String role : List.of("api", "standalone", "worker")) {
            try (var context = open(role, !"worker".equals(role))) {
                var mappings = context.getBean(RequestMappingHandlerMapping.class).getHandlerMethods().keySet();
                assertThat(mappings).noneMatch(mapping -> mapping.getPatternValues().contains(PATH));
                verifyNoInteractions(context.getBean(WorkerRunAccess.class), context.getBean(BenchmarkSourceInspector.class));
            }
        }
    }

    private String validBody() {
        return """
                {"worker_id":"worker-0","incarnation_id":"%s","source_version":0,"aliases":["api"]}
                """.formatted(incarnation);
    }

    private void authenticate(String authority) {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                actor, null, AuthorityUtils.createAuthorityList(authority)));
    }

    private static AnnotationConfigWebApplicationContext open(String role, boolean schemaV2) {
        var context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        TestPropertyValues.of("hgsdlc.application.role=" + role,
                "hgsdlc.test.worker-fixture=" + (schemaV2 ? "v2" : "legacy")).applyTo(context);
        context.register(WebConfiguration.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableMethodSecurity
    @Import(GlobalExceptionHandler.class)
    @ComponentScan(basePackageClasses = WorkerRunAccess.class, useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                    pattern = "ru\\.hgd\\.sdlc\\.adapters\\.internal\\.worker\\.WorkerBenchmarkSourceController"))
    static class WebConfiguration implements WebMvcConfigurer {
        @Bean
        WorkerRunAccess access() {
            return mock(WorkerRunAccess.class);
        }

        @Bean
        static BeanFactoryPostProcessor registerSourceInspectorMock() {
            return factory -> factory.registerSingleton("sources", mock(BenchmarkSourceInspector.class));
        }

        @Override
        public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
            resolvers.add(new AuthenticationPrincipalArgumentResolver());
        }
    }
}
