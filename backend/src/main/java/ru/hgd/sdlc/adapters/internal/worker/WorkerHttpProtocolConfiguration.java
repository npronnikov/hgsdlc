package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.server.RequestPath;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.multipart.MultipartResolver;
import org.springframework.web.multipart.support.StandardMultipartHttpServletRequest;
import org.springframework.web.multipart.support.StandardServletMultipartResolver;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPatternParser;
import ru.hgd.sdlc.adapters.rest.ApiError;

import java.io.IOException;

@Configuration(proxyBeanMethods = false)
public class WorkerHttpProtocolConfiguration implements WebMvcConfigurer, HandlerInterceptor {
    private static final String WORKER_PATHS = "/internal/worker/**";

    private final ObjectMapper mapper;

    WorkerHttpProtocolConfiguration(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns(WORKER_PATHS);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
        var mappedHandler = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
        if (!(mappedHandler instanceof HandlerMethod || mappedHandler instanceof HandlerFunction<?>)) {
            return true;
        }

        response.setHeader(WorkerHttpProtocol.VERSION_HEADER, WorkerHttpProtocol.VERSION);
        var versions = request.getHeaders(WorkerHttpProtocol.VERSION_HEADER);
        // Clients from the previous release send version 1 requests without a header.
        if (!versions.hasMoreElements()
                || (WorkerHttpProtocol.VERSION.equals(versions.nextElement()) && !versions.hasMoreElements())) {
            return true;
        }

        response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), ApiError.of("UNSUPPORTED_WORKER_PROTOCOL_VERSION",
                "Supported worker HTTP protocol version is " + WorkerHttpProtocol.VERSION));
        return false;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = "spring.servlet.multipart.enabled", havingValue = "true", matchIfMissing = true)
    @EnableConfigurationProperties(MultipartProperties.class)
    static class WorkerMultipartConfiguration {
        @Bean(name = DispatcherServlet.MULTIPART_RESOLVER_BEAN_NAME)
        @ConditionalOnMissingBean(MultipartResolver.class)
        StandardServletMultipartResolver workerMultipartResolver(MultipartProperties properties) {
            var workerPaths = PathPatternParser.defaultInstance.parse(WORKER_PATHS);
            var resolver = new StandardServletMultipartResolver() {
                @Override
                public MultipartHttpServletRequest resolveMultipart(HttpServletRequest request) {
                    var path = ServletRequestPathUtils.hasParsedRequestPath(request)
                            ? ServletRequestPathUtils.getParsedRequestPath(request)
                            : RequestPath.parse(request.getRequestURI(), request.getContextPath());
                    if (workerPaths.matches(path.pathWithinApplication())) {
                        // The dispatcher handles multipart before mapping. Defer body reads until the version check.
                        return new StandardMultipartHttpServletRequest(request, true);
                    }
                    return super.resolveMultipart(request);
                }
            };
            resolver.setResolveLazily(properties.isResolveLazily());
            resolver.setStrictServletCompliance(properties.isStrictServletCompliance());
            return resolver;
        }
    }
}
