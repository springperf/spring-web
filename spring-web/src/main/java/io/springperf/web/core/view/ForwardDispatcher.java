package io.springperf.web.core.view;

import java.util.Map;

import io.springperf.web.context.WebComponent;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;

/**
 * SPI for resolving the {@code forward:} view-name prefix.
 * <p>
 * Core and the view module do not implement Servlet {@code RequestDispatcher} semantics. The servlet bridge registers
 * an implementation that re-dispatches the current request to the target path with {@code DispatcherType.FORWARD},
 * including the filter chain mapped to that dispatch type. Without the bridge, {@code forward:} view names fail fast
 * with a clear error instead of silently rendering the target as a literal template name.
 * </p>
 */
public interface ForwardDispatcher extends WebComponent {

    /**
     * Re-dispatch the request to {@code path}. Model attributes are exposed to the target as request attributes.
     */
    void forward(String path, Map<String, ?> model, WebServerHttpRequest req, WebServerHttpResponse resp)
            throws Exception;
}
