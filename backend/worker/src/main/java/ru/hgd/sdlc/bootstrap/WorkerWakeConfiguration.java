package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.annotation.Order;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;
import ru.hgd.sdlc.adapters.internal.worker.WorkerWakeEndpoint;
import ru.hgd.sdlc.adapters.internal.worker.WorkerWakeRequest;
import ru.hgd.sdlc.adapters.http.auth.JsonAuthErrorHandler;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerWakeConfiguration {
    private static final String LOOPBACK = "127.0.0.1";

    @Bean
    @Conditional(WorkerExecutionMode.Managed.class)
    RouterFunction<ServerResponse> workerWakeRoute(OwnedRunDispatcher dispatcher, AuthorizationViews authorization,
            @Value("${hgsdlc.worker.local-wake-enabled:false}") boolean localWake) {
        return new WorkerWakeEndpoint(dispatcher, authorization, localWake).routes();
    }

    @Bean
    @Order(1)
    @Conditional(WorkerExecutionMode.Managed.class)
    @ConditionalOnProperty(name = "hgsdlc.worker.local-wake-enabled", havingValue = "true")
    SecurityFilterChain localWorkerWakeSecurity(HttpSecurity http, JsonAuthErrorHandler errors,
            @Value("${server.address:}") String address,
            @Value("${server.forward-headers-strategy:}") String forwardHeaders) throws Exception {
        if (!LOOPBACK.equals(address) || !"none".equalsIgnoreCase(forwardHeaders)) {
            throw new IllegalStateException("Local worker wake requires server.address=127.0.0.1 and server.forward-headers-strategy=none");
        }
        return http.securityMatcher(new AntPathRequestMatcher(WorkerWakeRequest.PATH, "POST"))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests.anyRequest().access((authentication, context) -> {
                    var request = context.getRequest();
                    return new AuthorizationDecision(LOOPBACK.equals(request.getRemoteAddr())
                            && LOOPBACK.equals(request.getLocalAddr()));
                }))
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(errors).accessDeniedHandler(errors))
                .build();
    }

    @Bean
    @Primary
    RunWorkerAdapter localOwnedRunWakeAdapter(ObjectProvider<OwnedRunDispatcher> dispatchers) {
        return runId -> {
            var dispatcher = dispatchers.getIfAvailable();
            if (dispatcher == null) {
                throw new RunWorkerUnavailableException("Worker dispatch is unavailable");
            }
            dispatcher.wake(runId);
        };
    }
}
