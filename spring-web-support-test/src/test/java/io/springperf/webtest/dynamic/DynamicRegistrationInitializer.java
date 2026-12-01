package io.springperf.webtest.dynamic;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import org.springframework.stereotype.Component;

import java.util.EnumSet;

/**
 * 在规范允许的窗口内（{@code contextInitialized}）动态注册 servlet 与 filter。
 * <p>
 * 本类就是「用户代码」：框架必须在派发 {@code contextInitialized} 之后才扫描/认领注册项， 否则这里登记的路由会被静默丢弃。
 * </p>
 */
@Component
public class DynamicRegistrationInitializer implements ServletContextListener {

    @Override
    public void contextInitialized(ServletContextEvent event) {
        ServletContext context = event.getServletContext();

        context.addServlet("dynHello", new DynHelloServlet()).addMapping("/dyn/hello");

        // jspFile 与 URL 映射解耦：/dyn/jsp-file 渲染固定的 /jsp/hello.jsp
        context.addJspFile("dynJsp", "/jsp/hello.jsp").addMapping("/dyn/jsp-file");

        // isMatchAfter=false：规范要求插到既有 filter 链之前（这里先于 dynHeader 执行）
        FilterRegistration.Dynamic before = context.addFilter("dynBefore", new DynBeforeFilter());
        before.addMappingForUrlPatterns(EnumSet.of(DispatcherType.REQUEST), false, "/dyn/*");

        FilterRegistration.Dynamic filter = context.addFilter("dynHeader", new DynHeaderFilter());
        filter.setInitParameter("headerValue", "on");
        filter.addMappingForUrlPatterns(EnumSet.of(DispatcherType.REQUEST), true, "/dyn/*");

        // FORWARD 与 REQUEST 分别映射同一目标路径：派发类型决定哪个 filter 生效
        FilterRegistration.Dynamic forwardOnly = context.addFilter("dynForwardOnly", new DynDispatchFilter());
        forwardOnly.setInitParameter("header", "X-Forward-Filter");
        forwardOnly.setInitParameter("value", "forward");
        forwardOnly.addMappingForUrlPatterns(EnumSet.of(DispatcherType.FORWARD), true,
                "/servlet-bridge/forward-target");

        FilterRegistration.Dynamic requestOnly = context.addFilter("dynRequestOnly", new DynDispatchFilter());
        requestOnly.setInitParameter("header", "X-Request-Only-Filter");
        requestOnly.setInitParameter("value", "request");
        requestOnly.addMappingForUrlPatterns(EnumSet.of(DispatcherType.REQUEST), true,
                "/servlet-bridge/forward-target");

        // INCLUDE 与 ASYNC 各自单独映射：这两条派发链此前完全没有端到端覆盖
        FilterRegistration.Dynamic includeOnly = context.addFilter("dynIncludeOnly", new DynIncludeFilter());
        includeOnly.addMappingForUrlPatterns(EnumSet.of(DispatcherType.INCLUDE), true,
                "/servlet-bridge/include-target");

        FilterRegistration.Dynamic asyncOnly = context.addFilter("dynAsyncOnly", new DynDispatchFilter());
        asyncOnly.setInitParameter("header", "X-Async-Filter");
        asyncOnly.setInitParameter("value", "async");
        asyncOnly.addMappingForUrlPatterns(EnumSet.of(DispatcherType.ASYNC), true, "/bridge/async/callable");

        // Servlet AsyncContext.dispatch(path)：同一目标路径上只应执行声明 ASYNC 的 filter。
        FilterRegistration.Dynamic asyncDispatchOnly = context.addFilter("dynAsyncDispatchOnly",
                new DynDispatchFilter());
        asyncDispatchOnly.setInitParameter("header", "X-Async-Dispatch-Filter");
        asyncDispatchOnly.setInitParameter("value", "async-dispatch");
        asyncDispatchOnly.addMappingForUrlPatterns(EnumSet.of(DispatcherType.ASYNC), true,
                "/servlet-bridge/async-dispatch-target");

        FilterRegistration.Dynamic requestAtAsyncTarget = context.addFilter("dynRequestAtAsyncTarget",
                new DynDispatchFilter());
        requestAtAsyncTarget.setInitParameter("header", "X-Request-At-Async-Target");
        requestAtAsyncTarget.setInitParameter("value", "request");
        requestAtAsyncTarget.addMappingForUrlPatterns(EnumSet.of(DispatcherType.REQUEST), true,
                "/servlet-bridge/async-dispatch-target");
    }
}
