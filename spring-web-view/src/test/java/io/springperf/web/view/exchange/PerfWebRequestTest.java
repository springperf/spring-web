package io.springperf.web.view.exchange;

import io.springperf.web.http.WebServerHttpRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.util.LinkedMultiValueMap;

import java.net.URI;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PerfWebRequestTest {

    private PerfWebRequest request(String uri) {
        WebServerHttpRequest nativeReq = mock(WebServerHttpRequest.class);
        when(nativeReq.getURI()).thenReturn(URI.create(uri));
        return new PerfWebRequest(nativeReq, "");
    }

    private PerfWebRequest requestWithoutUri() {
        return new PerfWebRequest(mock(WebServerHttpRequest.class), "");
    }

    @Test
    void getServerPort_explicitPort_isPreserved() {
        assertEquals(Integer.valueOf(8443), request("https://example.com:8443/page").getServerPort());
    }

    @Test
    void getServerPort_httpsWithoutPort_returns443() {
        assertEquals(Integer.valueOf(443), request("https://example.com/page").getServerPort());
    }

    @Test
    void getServerPort_httpWithoutPort_returns80() {
        assertEquals(Integer.valueOf(80), request("http://example.com/page").getServerPort());
    }

    @Test
    void getServerName_usesUriHost() {
        assertEquals("example.com", request("https://example.com:8443/page").getServerName());
    }

    @Test
    void getScheme_usesUriScheme() {
        assertEquals("https", request("https://example.com/page").getScheme());
    }

    @Test
    void getSchemeAndServerName_nullUri_useDefaults() {
        assertEquals("http", requestWithoutUri().getScheme());
        assertEquals("localhost", requestWithoutUri().getServerName());
        assertEquals(Integer.valueOf(80), requestWithoutUri().getServerPort());
    }

    @Test
    void getQueryString_withoutQuery_returnsNull() {
        assertNull(request("http://example.com/page").getQueryString());
        assertEquals("x=1", request("http://example.com/page?x=1").getQueryString());
    }

    @Test
    void getHeaderValues_missingHeader_returnsEmptyArray() {
        WebServerHttpRequest nativeReq = mock(WebServerHttpRequest.class);
        when(nativeReq.getHeaders()).thenReturn(new HttpHeaders());
        PerfWebRequest request = new PerfWebRequest(nativeReq, "");
        assertFalse(request.containsHeader("missing"));
        assertEquals(0, request.getHeaderCount());
        assertArrayEquals(new String[0], request.getHeaderValues("missing"));
    }

    @Test
    void getParameterValues_missingParameter_returnsEmptyArray() {
        WebServerHttpRequest nativeReq = mock(WebServerHttpRequest.class);
        when(nativeReq.getParameterMap()).thenReturn(new LinkedMultiValueMap<>());
        PerfWebRequest request = new PerfWebRequest(nativeReq, "");
        assertFalse(request.containsParameter("missing"));
        assertArrayEquals(new String[0], request.getParameterValues("missing"));
    }

    @Test
    void getParameterMap_reusesCachedArrayMapFromNativeRequest() {
        WebServerHttpRequest nativeReq = mock(WebServerHttpRequest.class);
        String[] values = { "1", "2" };
        Map<String, String[]> cached = java.util.Collections.singletonMap("a", values);
        when(nativeReq.getParameterMapArray()).thenReturn(cached);
        PerfWebRequest request = new PerfWebRequest(nativeReq, "");

        assertSame(cached, request.getParameterMap(), "应直接复用请求级缓存的参数 Map");
    }

    @Test
    void getParameterValues_copiesRequestedParameterWithoutBuildingArrayMap() {
        WebServerHttpRequest nativeReq = mock(WebServerHttpRequest.class);
        LinkedMultiValueMap<String, String> parameters = new LinkedMultiValueMap<>();
        parameters.add("a", "1");
        parameters.add("a", "2");
        when(nativeReq.getParameterMap()).thenReturn(parameters);
        PerfWebRequest request = new PerfWebRequest(nativeReq, "");

        assertArrayEquals(new String[] { "1", "2" }, request.getParameterValues("a"));
        assertArrayEquals(new String[0], request.getParameterValues("missing"));
        org.mockito.Mockito.verify(nativeReq, org.mockito.Mockito.never()).getParameterMapArray();
    }

    @Test
    void getParameterMap_fallsBackToParameterMapCopyWhenArrayMapUnavailable() {
        WebServerHttpRequest nativeReq = mock(WebServerHttpRequest.class);
        LinkedMultiValueMap<String, String> parameters = new LinkedMultiValueMap<>();
        parameters.add("a", "1");
        parameters.add("a", "2");
        when(nativeReq.getParameterMapArray()).thenReturn(null);
        when(nativeReq.getParameterMap()).thenReturn(parameters);
        PerfWebRequest request = new PerfWebRequest(nativeReq, "");

        assertEquals(1, request.getParameterMap().size());
        assertArrayEquals(new String[] { "1", "2" }, request.getParameterMap().get("a"));
    }

    @Test
    void cookieMethods_areEmptyByDefault() {
        PerfWebRequest request = requestWithoutUri();
        assertFalse(request.containsCookie("any"));
        assertEquals(0, request.getCookieCount());
        assertTrue(request.getAllCookieNames().isEmpty());
        assertTrue(request.getCookieMap().isEmpty());
        assertArrayEquals(new String[0], request.getCookieValues("any"));
    }
}
