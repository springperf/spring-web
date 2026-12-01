package io.springperf.web.core.filter;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WebFilterTest {

    /** 原生 WebFilter 的默认开关：只参与 REQUEST，其余派发类型一律不参与。 */
    @Test
    void defaultDispatchSwitches_onlyRequestIsEnabled() {
        WebFilter filter = new WebFilter() {
            @Override
            public void doFilter(io.springperf.web.http.WebServerHttpRequest request,
                    io.springperf.web.http.WebServerHttpResponse response, FilterChain chain) {
            }
        };

        assertTrue(filter.runOnRequestDispatch());
        assertFalse(filter.runOnForwardDispatch());
        assertFalse(filter.runOnIncludeDispatch());
        assertFalse(filter.runOnAsyncResultDispatch());
        assertFalse(filter.runOnServletAsyncDispatch());
    }
}
