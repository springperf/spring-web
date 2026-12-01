package io.springperf.web.view;

import java.util.Map;

import io.springperf.web.context.WebContext;
import io.springperf.web.core.view.ForwardDispatcher;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;

/**
 * View produced by the {@code forward:} view-name prefix.
 * <p>
 * The actual re-dispatch belongs to the Servlet bridge ({@link ForwardDispatcher}); this view only carries the target
 * path and delegates. No Content-Type is set here because a forward has no response body of its own — the target
 * handler decides it.
 * </p>
 */
public final class ForwardView implements View {

    private final String forwardPath;

    public ForwardView(String forwardPath) {
        if (forwardPath == null || forwardPath.trim().isEmpty()) {
            throw new IllegalArgumentException("forward: view name requires a non-empty target path");
        }
        this.forwardPath = forwardPath;
    }

    public String getForwardPath() {
        return forwardPath;
    }

    @Override
    public void render(Map<String, ?> model, WebServerHttpRequest req, WebServerHttpResponse resp) throws Exception {
        WebContext webContext = req.getWebContext();
        ForwardDispatcher dispatcher = webContext != null ? webContext.getWebComponent(ForwardDispatcher.class) : null;
        if (dispatcher == null) {
            throw new IllegalStateException("'forward:" + forwardPath + "' requires the Servlet bridge "
                    + "(spring-web-servlet module); no ForwardDispatcher is registered. "
                    + "Use 'redirect:' or return a view name directly instead.");
        }
        dispatcher.forward(forwardPath, model, req, resp);
    }
}
