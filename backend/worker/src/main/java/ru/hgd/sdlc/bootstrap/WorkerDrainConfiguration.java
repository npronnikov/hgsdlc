package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;
import ru.hgd.sdlc.adapters.http.auth.JsonAuthErrorHandler;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerDrainConfiguration {
    private static final String PATH = "/internal/worker/control/drain";
    private static final String LOOPBACK = "127.0.0.1";

    @Bean
    @Conditional(WorkerExecutionMode.Managed.class)
    @ConditionalOnProperty(name = "hgsdlc.worker.local-control-enabled", havingValue = "true")
    RouterFunction<ServerResponse> workerDrainRoute(WorkerRuntimeLifecycle lifecycle,
            @Value("${runtime.worker.shutdown-drain-timeout:120s}") Duration timeout) {
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalStateException("Worker shutdown drain timeout must be positive");
        }
        return RouterFunctions.route().POST(PATH, request -> lifecycle.beginDrain(timeout)
                ? ServerResponse.noContent().build()
                : ServerResponse.status(HttpStatus.SERVICE_UNAVAILABLE).build()).build();
    }

    @Bean
    @Order(1)
    @Conditional(WorkerExecutionMode.Managed.class)
    @ConditionalOnProperty(name = "hgsdlc.worker.local-control-enabled", havingValue = "true")
    SecurityFilterChain workerDrainSecurity(HttpSecurity http, JsonAuthErrorHandler errors,
            @Value("${server.forward-headers-strategy:}") String forwardHeaders) throws Exception {
        if (!"none".equalsIgnoreCase(forwardHeaders)) {
            throw new IllegalStateException("Local worker control requires server.forward-headers-strategy=none");
        }
        return http.securityMatcher(new AntPathRequestMatcher(PATH, "POST"))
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
}
