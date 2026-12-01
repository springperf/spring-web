package io.springperf.web.view;

import java.util.Collections;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.springperf.web.context.WebContext;
import io.springperf.web.core.view.ForwardDispatcher;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ForwardViewTest {

    @Test
    void constructor_emptyTarget_failsFast() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> new ForwardView("  "));
        assertTrue(ex.getMessage().contains("non-empty"));
    }

    @Test
    void render_delegatesToForwardDispatcher() throws Exception {
        ForwardView view = new ForwardView("/view/hello");
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        WebContext webContext = mock(WebContext.class);
        ForwardDispatcher dispatcher = mock(ForwardDispatcher.class);
        when(req.getWebContext()).thenReturn(webContext);
        when(webContext.getWebComponent(ForwardDispatcher.class)).thenReturn(dispatcher);
        Map<String, Object> model = Collections.singletonMap("name", "Perf");

        view.render(model, req, resp);

        verify(dispatcher).forward(eq("/view/hello"), eq(model), eq(req), eq(resp));
        assertEquals("/view/hello", view.getForwardPath());
    }

    @Test
    void render_withoutBridge_failsFast() {
        ForwardView view = new ForwardView("/view/hello");
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);
        WebContext webContext = mock(WebContext.class);
        when(req.getWebContext()).thenReturn(webContext);
        when(webContext.getWebComponent(any())).thenReturn(null);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> view.render(Collections.emptyMap(), req, resp));
        assertTrue(ex.getMessage().contains("spring-web-servlet"), "缺桥接时应给出明确依赖提示: " + ex.getMessage());
    }
}
