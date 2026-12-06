package io.springperf.web.view.exchange;

import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import org.thymeleaf.web.IWebApplication;
import org.thymeleaf.web.IWebExchange;
import org.thymeleaf.web.IWebRequest;
import org.thymeleaf.web.IWebSession;

import java.security.Principal;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 基于框架请求/响应的 {@link IWebExchange} 适配（零 Servlet 依赖）。
 * <p>
 * session / principal 在原生场景下为 {@code null}（核心框架无此概念）； Servlet 场景的子类可覆写相应方法补齐。
 * </p>
 *
 * @since 3.5.7
 */
public class PerfWebExchange implements IWebExchange {

    protected final IWebRequest request;
    protected final IWebApplication application;
    protected final String contextPath;
    /** 懒创建：视图链路常只读变量，不读写 exchange 属性时省去每请求的 Map + 只读视图包装。 */
    protected Map<String, Object> exchangeAttrs;
    private Set<String> allAttributeNamesView;
    protected final WebServerHttpRequest nativeReq;

    public PerfWebExchange(WebServerHttpRequest req, WebServerHttpResponse resp) {
        this.nativeReq = req;
        this.contextPath = req.getWebContext().getContextPath();
        this.request = new PerfWebRequest(req, contextPath);
        this.application = new PerfWebApplication();
    }

    @Override
    public IWebRequest getRequest() {
        return request;
    }

    @Override
    public IWebSession getSession() {
        return null;
    }

    @Override
    public IWebApplication getApplication() {
        return application;
    }

    @Override
    public Principal getPrincipal() {
        return null;
    }

    @Override
    public Locale getLocale() {
        return nativeReq.getLocale();
    }

    @Override
    public String getContentType() {
        return null;
    }

    @Override
    public String getCharacterEncoding() {
        return nativeReq.getCharacterEncoding() != null ? nativeReq.getCharacterEncoding().name() : "UTF-8";
    }

    private Map<String, Object> attributes() {
        if (exchangeAttrs == null) {
            exchangeAttrs = new HashMap<>(4);
            allAttributeNamesView = java.util.Collections.unmodifiableSet(exchangeAttrs.keySet());
        }
        return exchangeAttrs;
    }

    @Override
    public boolean containsAttribute(String name) {
        return exchangeAttrs != null && exchangeAttrs.containsKey(name);
    }

    @Override
    public int getAttributeCount() {
        return exchangeAttrs != null ? exchangeAttrs.size() : 0;
    }

    /**
     * 只读视图缓存：{@code keySet()} 是活视图，包装它不影响后续写入的可见性， 但视图渲染路径会反复调用，逐次新建包装属白扔。
     */
    @Override
    public Set<String> getAllAttributeNames() {
        if (allAttributeNamesView == null) {
            attributes();
        }
        return allAttributeNamesView;
    }

    @Override
    public Map<String, Object> getAttributeMap() {
        return attributes();
    }

    @Override
    public Object getAttributeValue(String name) {
        return exchangeAttrs != null ? exchangeAttrs.get(name) : null;
    }

    @Override
    public void setAttributeValue(String name, Object value) {
        attributes().put(name, value);
    }

    @Override
    public void removeAttribute(String name) {
        if (exchangeAttrs != null) {
            exchangeAttrs.remove(name);
        }
    }

    @Override
    public String transformURL(String url) {
        if (url == null)
            return null;
        if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("//")) {
            return url;
        }
        if (url.startsWith("/")) {
            return contextPath + url;
        }
        return contextPath + "/" + url;
    }
}
