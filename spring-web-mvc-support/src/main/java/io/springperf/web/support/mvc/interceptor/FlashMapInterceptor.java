package io.springperf.web.support.mvc.interceptor;

import io.springperf.web.core.interceptor.HandlerInterceptor;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.support.mvc.flash.FlashMapSupport;
import org.springframework.core.Ordered;

/**
 * FlashMap 生命周期拦截器：
 * <ul>
 * <li>{@code preHandle}：handler 前从 session 恢复 flash 到 Model（一次性消费）；</li>
 * <li>{@code postHandle}：handler 后（返回值已渲染成 redirect 响应）把输出 flash 存入 session。</li>
 * </ul>
 * order 取较高优先级，确保 flash 恢复发生在依赖 Model 的 {@code @SessionAttributes} 拦截器之前。
 */
public class FlashMapInterceptor implements HandlerInterceptor, Ordered {

    @Override
    public boolean preHandle(WebServerHttpRequest request, WebServerHttpResponse response, Object handler)
            throws Exception {
        FlashMapSupport.retrieveInputFlashMap(request, response);
        return true;
    }

    @Override
    public void postHandle(WebServerHttpRequest request, WebServerHttpResponse response, Object handler, Object result)
            throws Exception {
        FlashMapSupport.saveOutputFlashMap(request, response);
    }

    @Override
    public int getOrder() {
        // 早于 SessionAttributesInterceptor（未实现 Ordered，注册项默认 order=0）：flash 先入 Model 再参与会话属性同步
        return Ordered.HIGHEST_PRECEDENCE + 100;
    }
}
