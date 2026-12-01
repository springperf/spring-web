package io.springperf.web.support.mvc.arg.provider;

import io.springperf.web.core.mapping.MappingHandlerMethod;
import io.springperf.web.http.RequestContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.support.mvc.flash.FlashMapSupport;
import org.junit.jupiter.api.Test;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.ui.ModelMap;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RedirectAttributesArgumentResolverProviderTest {

    private final RedirectAttributesArgumentResolverProvider provider = new RedirectAttributesArgumentResolverProvider();

    static class Controller {
        public void handler(RedirectAttributes attrs, ModelMap model) {
        }
    }

    private static MethodParameter param(int index) throws Exception {
        MethodParameter p = new MethodParameter(
                Controller.class.getMethod("handler", RedirectAttributes.class, ModelMap.class), index);
        p.initParameterNameDiscovery(new DefaultParameterNameDiscoverer());
        return p;
    }

    @Test
    void supports_onlyRedirectAttributes() throws Exception {
        assertTrue(provider.supports(param(0), mock(MappingHandlerMethod.class)));
        assertFalse(provider.supports(param(1), mock(MappingHandlerMethod.class)));
    }

    @Test
    void order_beforeGenericModelProvider() {
        assertTrue(provider.getOrder() < Ordered.HIGHEST_PRECEDENCE + 100,
                "必须早于 ModelArgumentResolverProvider，否则 RedirectAttributes 会被当作普通 Model 认领");
    }

    @Test
    void getResolver_returnsModelMapBoundToSharedModel() throws Exception {
        WebServerHttpRequest req = mock(WebServerHttpRequest.class);
        RequestContext ctx = mock(RequestContext.class);
        Map<io.springperf.web.http.RequestAttribute<?>, Object> attrs = new HashMap<>();
        ModelMap shared = new ExtendedModelMap();
        doAnswer(inv -> {
            io.springperf.web.http.RequestAttribute<?> key = inv.getArgument(0);
            if ("ModelMap".equals(key.getType().getSimpleName())) {
                return shared;
            }
            return attrs.get(key);
        }).when(ctx).getAttribute(any(io.springperf.web.http.RequestAttribute.class));
        doAnswer(inv -> {
            attrs.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(ctx).setAttribute(any(io.springperf.web.http.RequestAttribute.class), any());
        when(req.getRequestContext()).thenReturn(ctx);

        Object resolved = provider.getResolver(param(0), mock(MappingHandlerMethod.class), null).resolveArgument(req,
                mock(io.springperf.web.http.WebServerHttpResponse.class));

        assertInstanceOf(RedirectAttributesModelMap.class, resolved);
        RedirectAttributesModelMap resolvedAttrs = (RedirectAttributesModelMap) resolved;
        resolvedAttrs.addAttribute("q", "kept");
        assertEquals("kept", shared.get("q"), "普通属性应进入共享 Model");
        assertSame(resolvedAttrs, FlashMapSupport.getOrCreate(req), "同一请求应复用同一 RedirectAttributes 实例");
    }
}
