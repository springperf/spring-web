package org.springframework.web.servlet.support;

import java.util.Map;

import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.support.mvc.flash.FlashMapSupport;
import io.springperf.web.support.servlet.PerfHttpServletRequest;
import io.springperf.web.support.servlet.PerfHttpServletResponse;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

/**
 * Spring MVC {@code RequestContextUtils} 的镜像实现，只保留 flash 相关 API。
 * <p>
 * 本框架在 {@code postHandle} 自动保存 output flash；通过本类拿到的 map 与 {@link RedirectAttributes} 写入的是同一份 live map，
 * 因此 {@code RequestContextUtils.getOutputFlashMap(request).put(...)} 与原生 Spring MVC 一样会被重定向保存。
 * </p>
 */
public final class RequestContextUtils {

    private RequestContextUtils() {
    }

    /** 本次请求从 session 恢复的 input flash；未命中时返回 null。 */
    public static Map<String, ?> getInputFlashMap(HttpServletRequest request) {
        return FlashMapSupport.getInputFlashMap(webRequest(request));
    }

    /** 本次请求的 output flash（live map），写入属性会随重定向保存到 session，不进入 redirect query。 */
    public static Map<String, ?> getOutputFlashMap(HttpServletRequest request) {
        return FlashMapSupport.getOrCreate(webRequest(request)).getFlashAttributes();
    }

    /**
     * 显式保存 output flash，与 Spring MVC 的同名 API 对齐。框架默认已在 {@code postHandle} 保存，
     * 调用方显式保存后清空本次请求的 output flash，避免重复存入 session。
     */
    public static void saveOutputFlashMap(String location, HttpServletRequest request, HttpServletResponse response) {
        WebServerHttpRequest webRequest = webRequest(request);
        FlashMapSupport.saveOutputFlashMap(webRequest, webResponse(response), location);
        FlashMapSupport.clearOutputFlashMap(webRequest);
    }

    private static WebServerHttpRequest webRequest(HttpServletRequest request) {
        ServletRequest current = request;
        while (current instanceof HttpServletRequestWrapper) {
            ServletRequest next = ((HttpServletRequestWrapper) current).getRequest();
            if (next == current) {
                break;
            }
            current = next;
        }
        if (current instanceof PerfHttpServletRequest) {
            return ((PerfHttpServletRequest) current).getWebRequest();
        }
        throw new IllegalArgumentException("Cannot resolve framework request from " + request.getClass().getName());
    }

    private static WebServerHttpResponse webResponse(HttpServletResponse response) {
        ServletResponse current = response;
        while (current instanceof HttpServletResponseWrapper) {
            ServletResponse next = ((HttpServletResponseWrapper) current).getResponse();
            if (next == current) {
                break;
            }
            current = next;
        }
        if (current instanceof PerfHttpServletResponse) {
            return ((PerfHttpServletResponse) current).getResponse();
        }
        throw new IllegalArgumentException("Cannot resolve framework response from " + response.getClass().getName());
    }
}
