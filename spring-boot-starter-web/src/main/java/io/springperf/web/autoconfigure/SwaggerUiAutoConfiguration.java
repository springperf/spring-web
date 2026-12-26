package io.springperf.web.autoconfigure;

import io.springperf.web.autoconfigure.openapi.OpenApiDocController;
import io.springperf.web.core.resource.ResourceHandlerRegistration;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Auto-configuration for Swagger UI endpoints and static resources.
 * <p>
 * When {@code springdoc-openapi-common} and {@code swagger-ui} webjar are on the classpath, this configuration
 * provides:
 * <ul>
 * <li>{@link OpenApiDocController} — {@code /v3/api-docs}, {@code /v3/api-docs/swagger-config}, and
 * {@code /swagger-ui.html} redirect endpoints</li>
 * <li>{@link ResourceHandlerRegistration} — serves Swagger UI static resources from the webjar under
 * {@code /swagger-ui/**}</li>
 * </ul>
 * <p>
 * Users can override individual beans, e.g. define their own {@code OpenApiDocController} or a custom
 * {@code ResourceHandlerRegistration} named {@code swaggerUiResourceHandler}.
 * </p>
 * <p>
 * {@code springperf.openapi.enabled=false} backs off this whole configuration (the docs controller depends on the
 * {@link OpenApiCustomizer} created by {@link OpenApiAutoConfiguration}); {@code springperf.swagger-ui.enabled=false}
 * only backs off the static resource handler.
 * </p>
 *
 * @see OpenApiAutoConfiguration
 */
@AutoConfiguration
@AutoConfigureAfter(OpenApiAutoConfiguration.class)
@ConditionalOnClass(OpenApiCustomizer.class)
@ConditionalOnProperty(prefix = "springperf.openapi", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties({ SwaggerUiProperties.class, OpenApiProperties.class })
public class SwaggerUiAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public OpenApiDocController openApiDocController(
            @Qualifier("springWebOpenApiCustomizer") OpenApiCustomizer openApiCustomiser,
            OpenApiProperties openApiProperties) {
        return new OpenApiDocController(openApiCustomiser, openApiProperties);
    }

    @Bean
    @ConditionalOnProperty(prefix = "springperf.swagger-ui", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean(name = "swaggerUiResourceHandler")
    public ResourceHandlerRegistration swaggerUiResourceHandler(SwaggerUiProperties swaggerUiProperties) {
        return new ResourceHandlerRegistration("/swagger-ui/**").addResourceLocations(
                "classpath:/META-INF/resources/webjars/swagger-ui/" + swaggerUiProperties.getWebjarVersion() + "/");
    }
}
