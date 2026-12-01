package io.springperf.web.support.mvc.view;

import io.springperf.web.http.RequestContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.support.servlet.ServletAttribute;
import io.springperf.web.support.servlet.context.ServletAdapterContext;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SpringViewResolverAdapterTest {

    private WebServerHttpRequest requestWithAdapter(ServletAdapterContext adapterContext) {
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        RequestContext ctx = mock(RequestContext.class);
        when(ctx.getAttribute(ServletAttribute.getAttributeKey())).thenReturn(adapterContext);
        when(req.getRequestContext()).thenReturn(ctx);
        return req;
    }

    @Test
    void resolveViewName_delegatesAndWrapsSpringView() throws Exception {
        org.springframework.web.servlet.ViewResolver delegate = mock(
                org.springframework.web.servlet.ViewResolver.class);
        org.springframework.web.servlet.View springView = mock(org.springframework.web.servlet.View.class);
        when(delegate.resolveViewName("home", Locale.US)).thenReturn(springView);
        when(springView.getContentType()).thenReturn("application/json");

        SpringViewResolverAdapter adapter = new SpringViewResolverAdapter(delegate, 0);
        io.springperf.web.view.View view = adapter.resolveViewName("home", Locale.US, mock(WebServerHttpRequest.class));

        assertNotNull(view);
        assertEquals("application/json", view.getContentType(), "Content-Type 应由 Spring View 决定");
    }

    @Test
    void resolveViewName_springResolverReturnsNull_returnsNull() throws Exception {
        org.springframework.web.servlet.ViewResolver delegate = mock(
                org.springframework.web.servlet.ViewResolver.class);
        when(delegate.resolveViewName("missing", Locale.US)).thenReturn(null);

        SpringViewResolverAdapter adapter = new SpringViewResolverAdapter(delegate, 0);
        assertNull(adapter.resolveViewName("missing", Locale.US, mock(WebServerHttpRequest.class)));
    }

    @Test
    void render_reusesRequestLevelServletAdapterContext() throws Exception {
        org.springframework.web.servlet.ViewResolver delegate = mock(
                org.springframework.web.servlet.ViewResolver.class);
        org.springframework.web.servlet.View springView = mock(org.springframework.web.servlet.View.class);
        when(delegate.resolveViewName("home", Locale.US)).thenReturn(springView);

        ServletAdapterContext adapterContext = mock(ServletAdapterContext.class);
        HttpServletRequest servletRequest = mock(HttpServletRequest.class);
        HttpServletResponse servletResponse = mock(HttpServletResponse.class);
        when(adapterContext.getRequest()).thenReturn(servletRequest);
        when(adapterContext.getResponse()).thenReturn(servletResponse);
        WebServerHttpRequest req = requestWithAdapter(adapterContext);
        WebServerHttpResponse resp = mock(WebServerHttpResponse.class);

        SpringViewResolverAdapter adapter = new SpringViewResolverAdapter(delegate, 0);
        io.springperf.web.view.View view = adapter.resolveViewName("home", Locale.US, req);
        Map<String, Object> model = java.util.Collections.singletonMap("name", "Perf");
        view.render(model, req, resp);

        verify(springView).render(eq(model), eq(servletRequest), eq(servletResponse));
    }
}
