package io.springperf.webtest;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = { "io.springperf.webtest" })
public class TestApplication {

    /** 验证 configureViewResolvers 桥接：只处理专属视图名，不影响其他视图用例。 */
    @org.springframework.context.annotation.Bean
    org.springframework.web.servlet.config.annotation.WebMvcConfigurer springViewResolverConfigurer() {
        return new org.springframework.web.servlet.config.annotation.WebMvcConfigurer() {
            @Override
            public void configureViewResolvers(
                    org.springframework.web.servlet.config.annotation.ViewResolverRegistry registry) {
                registry.viewResolver(
                        (viewName, locale) -> "spring-view-e2e".equals(viewName) ? (model, request, response) -> {
                            response.setContentType("text/plain;charset=UTF-8");
                            response.getWriter().write("spring-view-bridge-ok");
                        } : null);
            }

            @Override
            public void configureContentNegotiation(
                    org.springframework.web.servlet.config.annotation.ContentNegotiationConfigurer configurer) {
                configurer.mediaType("json", org.springframework.http.MediaType.APPLICATION_JSON);
            }
        };
    }

    public static void main(String[] args) {
        SpringApplication.run(TestApplication.class, args);
    }
}
