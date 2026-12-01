package io.springperf.web.support.servlet;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.springperf.web.http.WebServerHttpRequest;
import jakarta.servlet.http.HttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ServletForwardDispatcherTest {

    @Test
    void resolveTargetPath_absoluteStaysUnchanged() {
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);

        assertEquals("/view/hello?name=x", ServletForwardDispatcher.resolveTargetPath("/view/hello?name=x", req));
    }

    @Test
    void resolveTargetPath_relativeUsesCurrentDirectory() {
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        org.mockito.Mockito.when(req.getPath()).thenReturn("/view/forward");

        assertEquals("/view/hello", ServletForwardDispatcher.resolveTargetPath("hello", req));
        assertEquals("/view/hello?name=x", ServletForwardDispatcher.resolveTargetPath("hello?name=x", req));
    }

    @Test
    void exposeModelAsRequestAttributes_setsValuesAndRemovesNulls() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("name", "Perf");
        model.put("empty", null);

        ServletForwardDispatcher.exposeModelAsRequestAttributes(model, request);

        verify(request).setAttribute("name", "Perf");
        verify(request).removeAttribute("empty");
    }
}
