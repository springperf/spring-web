package io.springperf.web.support.mvc.view;

import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.support.servlet.ServletAttribute;
import io.springperf.web.support.servlet.context.ServletAdapterContext;
import org.springframework.core.annotation.AnnotationAwareOrderUtils;
import org.springframework.lang.Nullable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 把 Spring MVC 的 {@link org.springframework.web.servlet.ViewResolver} 适配为框架原生视图解析器。
 * <p>
 * 由 {@code WebMvcConfigurer#configureViewResolvers} 桥接器注册；解析出的 Spring {@code View} 再通过 Servlet 桥接包装器渲染，因此自定义 View
 * 仍可使用标准的 {@code HttpServletRequest} / {@code HttpServletResponse} API。
 * </p>
 */
public class SpringViewResolverAdapter implements io.springperf.web.view.ViewResolver {

    private static final Map<org.springframework.web.servlet.ViewResolver, String> COMPONENT_NAMES = Collections
            .synchronizedMap(new IdentityHashMap<>());

    private static final AtomicLong NEXT_INSTANCE_ID = new AtomicLong(1);

    private final org.springframework.web.servlet.ViewResolver delegate;
    private final int fallbackOrder;

    public SpringViewResolverAdapter(org.springframework.web.servlet.ViewResolver delegate, int fallbackOrder) {
        this.delegate = delegate;
        this.fallbackOrder = fallbackOrder;
    }

    @Override
    public String getComponentName() {
        // 同 FilterWrapper 的实例级命名：identityHashCode 碰撞会让容器按名去重时静默丢掉一个 resolver
        return COMPONENT_NAMES.computeIfAbsent(delegate,
                d -> "springViewResolver:" + d.getClass().getName() + "@" + NEXT_INSTANCE_ID.getAndIncrement());
    }

    @Override
    public int getOrder() {
        Integer order = AnnotationAwareOrderUtils.findOrder(delegate);
        return order != null ? order : fallbackOrder;
    }

    @Nullable
    @Override
    public io.springperf.web.view.View resolveViewName(String viewName, Locale locale, WebServerHttpRequest req)
            throws Exception {
        org.springframework.web.servlet.View view = delegate.resolveViewName(viewName, locale);
        return view == null ? null : new SpringViewAdapter(view);
    }

    /** Spring View 的适配器：用 Servlet 桥接包装器执行标准 {@code render(model, request, response)}。 */
    private static final class SpringViewAdapter implements io.springperf.web.view.View {

        private final org.springframework.web.servlet.View delegate;

        private SpringViewAdapter(org.springframework.web.servlet.View delegate) {
            this.delegate = delegate;
        }

        @Nullable
        @Override
        public String getContentType() {
            return delegate.getContentType();
        }

        @Override
        public void render(Map<String, ?> model, WebServerHttpRequest req,
                io.springperf.web.http.WebServerHttpResponse resp) throws Exception {
            // 复用请求级 ServletAdapterContext：每次 new 包装器会丢掉 Writer 缓存、提交前回调与
            // FilterWrapper 的委托关系，Spring View 侧看到的响应状态也会与真实请求脱节
            ServletAdapterContext adapterContext = ServletAttribute.getAdapterContext(req, resp);
            delegate.render(model, adapterContext.getRequest(), adapterContext.getResponse());
        }
    }
}
