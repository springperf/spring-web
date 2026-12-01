package io.springperf.web.support.servlet;

import java.util.Map;

import io.springperf.web.context.BaseWebComponent;
import io.springperf.web.core.view.ForwardDispatcher;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.support.servlet.context.ServletAdapterContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Servlet-bridge implementation of {@link ForwardDispatcher}.
 * <p>
 * Delegates to {@link PerfRequestDispatcher#forward} so that {@code forward:} view names get the same semantics as an
 * explicit {@code RequestDispatcher.forward}: FORWARD dispatch type (both Servlet and core), FORWARD_* request
 * attributes, buffer reset, re-mapping and the FORWARD-mapped filter chain. Model attributes are exposed as request
 * attributes, like Spring MVC's {@code InternalResourceView} does.
 * </p>
 */
public class ServletForwardDispatcher extends BaseWebComponent implements ForwardDispatcher {

    @Override
    public void forward(String path, Map<String, ?> model, WebServerHttpRequest req, WebServerHttpResponse resp)
            throws Exception {
        ServletAdapterContext adapterContext = ServletAttribute.getAdapterContext(req, resp);
        HttpServletRequest servletRequest = adapterContext.getRequest();
        HttpServletResponse servletResponse = adapterContext.getResponse();
        // PerfRequestDispatcher.forward() 已能穿透 HttpServletRequestWrapper 落到 PerfHttpServletRequest，
        // 这里不需要（也不应）重复标记派发类型。
        exposeModelAsRequestAttributes(model, servletRequest);
        new PerfRequestDispatcher(resolveTargetPath(path, req)).forward(servletRequest, servletResponse);
    }

    /** Spring MVC exposes model entries as request attributes; a null value removes a same-named attribute. */
    static void exposeModelAsRequestAttributes(Map<String, ?> model, HttpServletRequest request) {
        if (model == null) {
            return;
        }
        for (Map.Entry<String, ?> entry : model.entrySet()) {
            String name = entry.getKey();
            if (name == null) {
                continue;
            }
            if (entry.getValue() == null) {
                request.removeAttribute(name);
            } else {
                request.setAttribute(name, entry.getValue());
            }
        }
    }

    /** Relative forward targets are resolved against the directory of the current request path. */
    static String resolveTargetPath(String path, WebServerHttpRequest req) {
        if (path == null || path.startsWith("/")) {
            return path;
        }
        String current = req.getPath();
        int lastSlash = current == null ? -1 : current.lastIndexOf('/');
        return (lastSlash >= 0 ? current.substring(0, lastSlash + 1) : "/") + path;
    }
}
