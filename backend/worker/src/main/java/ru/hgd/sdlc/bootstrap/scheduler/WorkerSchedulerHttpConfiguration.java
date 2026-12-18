package ru.hgd.sdlc.bootstrap.scheduler;

import org.apache.catalina.connector.Connector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;
import ru.hgd.sdlc.adapters.internal.scheduler.SchedulerHttpProtocol;
import ru.hgd.sdlc.adapters.internal.scheduler.WorkerSchedulerEndpoint;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;

@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'${hgsdlc.application.role:standalone}' == 'worker' && ${hgsdlc.scheduler.enabled:false}")
public class WorkerSchedulerHttpConfiguration {
    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> schedulerInternalConnector(
            @Value("${hgsdlc.scheduler.internal-port:8081}") int port,
            @Value("${server.port:8080}") int publicPort, @Value("${server.address:}") String address) {
        if (port < 1 || port > 65535 || port == publicPort) {
            throw new IllegalStateException("Scheduler private port must differ from the main Worker HTTP port");
        }
        return factory -> {
            Connector connector = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
            connector.setPort(port);
            if (!address.isBlank()) connector.setProperty("address", address);
            factory.addAdditionalTomcatConnectors(connector);
        };
    }

    @Bean
    SchedulerHttpProtocol workerSchedulerProtocol(
            @Value("${hgsdlc.scheduler.transport-key:${runtime.external-gate.secret-store-encryption-key:}}") String key) {
        return new SchedulerHttpProtocol(key);
    }

    @Bean
    RouterFunction<ServerResponse> schedulerWorkerRoutes(WorkerSchedulerReceiver receiver,
            SchedulerHttpProtocol protocol, @Value("${hgsdlc.scheduler.internal-port:8081}") int port) {
        return new WorkerSchedulerEndpoint(receiver, protocol, port).routes();
    }

    @Bean
    @Order(0)
    SecurityFilterChain schedulerPrivateSecurity(HttpSecurity http,
            @Value("${hgsdlc.scheduler.internal-port:8081}") int port) throws Exception {
        var execute = new AntPathRequestMatcher(SchedulerHttpProtocol.EXECUTE_PATH, "POST");
        var status = new AntPathRequestMatcher(SchedulerHttpProtocol.STATUS_PATH, "GET");
        var wake = new AntPathRequestMatcher(SchedulerHttpProtocol.WAKE_PATH, "POST");
        var prefix = new AntPathRequestMatcher(SchedulerHttpProtocol.BASE_PATH + "/**");
        return http.securityMatcher(request -> request.getLocalPort() == port || prefix.matches(request))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests.anyRequest().access((authentication, context) -> {
                    var request = context.getRequest();
                    return new AuthorizationDecision(request.getLocalPort() == port
                            && (execute.matches(request) || status.matches(request) || wake.matches(request)));
                }))
                .build();
    }
}
