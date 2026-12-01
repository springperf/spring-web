package io.springperf.web.core.async;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.springperf.web.http.RequestAttribute;
import io.springperf.web.http.RequestContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;

@ExtendWith(MockitoExtension.class)
class AsyncSupportUtilsTest {

    @Mock
    WebServerHttpRequest request;

    @Mock
    WebServerHttpResponse response;

    @Mock
    RequestContext requestContext;

    @Test
    void isAsyncRequest_noAttribute_returnsFalse() {
        when(request.getRequestContext()).thenReturn(requestContext);

        assertFalse(AsyncSupportUtils.isAsyncRequest(request));
    }

    @Test
    void isAsyncRequest_notStarted_returnsFalse() {
        PerfAsyncWebRequest asyncWebRequest = mock(PerfAsyncWebRequest.class);
        when(asyncWebRequest.isAsyncStarted()).thenReturn(false);
        when(request.getRequestContext()).thenReturn(requestContext);
        when(requestContext.getAttribute(any(RequestAttribute.class))).thenReturn(asyncWebRequest);

        assertFalse(AsyncSupportUtils.isAsyncRequest(request));
    }

    @Test
    void isAsyncRequest_started_returnsTrue() {
        PerfAsyncWebRequest asyncWebRequest = mock(PerfAsyncWebRequest.class);
        when(asyncWebRequest.isAsyncStarted()).thenReturn(true);
        when(request.getRequestContext()).thenReturn(requestContext);
        when(requestContext.getAttribute(any(RequestAttribute.class))).thenReturn(asyncWebRequest);

        assertTrue(AsyncSupportUtils.isAsyncRequest(request));
    }

    @Test
    void getAsyncWebRequestOrNull_existing_returnsSame() {
        PerfAsyncWebRequest asyncWebRequest = mock(PerfAsyncWebRequest.class);
        when(request.getRequestContext()).thenReturn(requestContext);
        when(requestContext.getAttribute(any(RequestAttribute.class))).thenReturn(asyncWebRequest);

        assertSame(asyncWebRequest, AsyncSupportUtils.getAsyncWebRequestOrNull(request));
    }

    @Test
    void getAsyncWebRequestOrNull_noAttribute_returnsNullAndDoesNotCreate() {
        when(request.getRequestContext()).thenReturn(requestContext);

        assertNull(AsyncSupportUtils.getAsyncWebRequestOrNull(request));
        verify(requestContext, never()).setAttribute(any(RequestAttribute.class), any());
    }

    @Test
    void getAsyncWebRequest_existing_returnsSame() {
        PerfAsyncWebRequest asyncWebRequest = mock(PerfAsyncWebRequest.class);
        when(request.getRequestContext()).thenReturn(requestContext);
        when(requestContext.getAttribute(any(RequestAttribute.class))).thenReturn(asyncWebRequest);

        assertSame(asyncWebRequest, AsyncSupportUtils.getAsyncWebRequest(request, response));
        verify(requestContext, never()).setAttribute(any(RequestAttribute.class), any());
    }

    @Test
    void getAsyncWebRequest_notExists_createsNew() {
        when(request.getRequestContext()).thenReturn(requestContext);

        PerfAsyncWebRequest result = AsyncSupportUtils.getAsyncWebRequest(request, response);
        assertNotNull(result);
        verify(requestContext).setAttribute(any(RequestAttribute.class), same(result));
    }
}
