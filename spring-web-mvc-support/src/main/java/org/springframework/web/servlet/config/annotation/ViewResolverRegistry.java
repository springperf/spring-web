package org.springframework.web.servlet.config.annotation;

import org.springframework.core.Ordered;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Spring MVC {@code ViewResolverRegistry} 的镜像实现。
 * <p>
 * 收集 {@code WebMvcConfigurer#configureViewResolvers} 中注册的 Spring ViewResolver， 由 {@code WebMvcConfigurerBridge}
 * 适配成框架原生视图解析器。引擎快捷方法（{@code jsp()}、{@code freeMarker()} 等） 不适用本框架，未在此镜像中提供。
 * </p>
 */
public class ViewResolverRegistry {

    private final List<org.springframework.web.servlet.ViewResolver> viewResolvers = new ArrayList<>();
    private int order = Ordered.LOWEST_PRECEDENCE;

    /** 注册一个或多个 Spring MVC ViewResolver，由桥接器在启动期转换为框架组件。 */
    public ViewResolverRegistry viewResolver(org.springframework.web.servlet.ViewResolver... resolvers) {
        this.viewResolvers.addAll(Arrays.asList(resolvers));
        return this;
    }

    /** 为未显式标注 order 的解析器设置默认顺序。 */
    public ViewResolverRegistry order(int order) {
        this.order = order;
        return this;
    }

    public List<org.springframework.web.servlet.ViewResolver> getViewResolvers() {
        return Collections.unmodifiableList(viewResolvers);
    }

    public int getOrder() {
        return order;
    }
}
