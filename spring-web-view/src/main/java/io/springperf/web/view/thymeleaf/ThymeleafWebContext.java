package io.springperf.web.view.thymeleaf;

import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.view.DefaultWebExchangeProvider;
import io.springperf.web.view.WebExchangeProvider;
import org.thymeleaf.context.IContext;
import org.thymeleaf.context.IWebContext;
import org.thymeleaf.web.IWebApplication;
import org.thymeleaf.web.IWebExchange;
import org.thymeleaf.web.IWebRequest;
import org.thymeleaf.web.IWebSession;

import java.security.Principal;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Thymeleaf {@link IWebContext} 实现。
 * <p>
 * 变量/区域来自 {@link IContext} 委托；web 能力（session / principal / cookie / contextPath）由 {@link WebExchangeProvider}
 * 按运行环境提供：原生场景为 {@link DefaultWebExchangeProvider}（session 为 null），Servlet 场景由 servlet 模块提供 真实 session / principal。
 * </p>
 *
 * @since 3.5.7
 */
public class ThymeleafWebContext implements IWebContext {

    private final IContext delegate;
    private final IWebExchange exchange;
    /** 渲染专用模式：变量名集合返回空，让引擎跳过 model 复制，由 exchange 按需暴露 model/session。 */
    private final boolean variablesViaExchange;

    /**
     * 使用默认 provider（纯框架，session / principal 为 {@code null}）。
     * <p>
     * 保留此构造以兼容既有调用方；Spring 容器装配场景请用
     * {@link #ThymeleafWebContext(Map, Locale, WebServerHttpRequest, WebServerHttpResponse, WebExchangeProvider)}。
     * </p>
     */
    public ThymeleafWebContext(Map<String, ?> model, Locale locale, WebServerHttpRequest req,
            WebServerHttpResponse resp) {
        this(model, locale, req, resp, new DefaultWebExchangeProvider());
    }

    public ThymeleafWebContext(Map<String, ?> model, Locale locale, WebServerHttpRequest req,
            WebServerHttpResponse resp, WebExchangeProvider provider) {
        this(model, locale, req, resp, provider, false);
    }

    /**
     * 渲染专用上下文：{@link IContext#getVariableNames()} 返回空集，使
     * {@code StandardEngineContextFactory} 不再把 model/session 复制进 LinkedHashMap 与 exchange；模板变量由
     * {@link ModelBackedWebExchange} 直接按层读取（overlay &gt; model &gt; session &gt; 原 exchange）。
     */
    static ThymeleafWebContext forRender(Map<String, ?> model, Locale locale, WebServerHttpRequest req,
            WebServerHttpResponse resp, WebExchangeProvider provider) {
        return new ThymeleafWebContext(model, locale, req, resp, provider, true);
    }

    private ThymeleafWebContext(Map<String, ?> model, Locale locale, WebServerHttpRequest req,
            WebServerHttpResponse resp, WebExchangeProvider provider, boolean variablesViaExchange) {
        WebExchangeProvider p = provider != null ? provider : new DefaultWebExchangeProvider();
        IWebExchange baseExchange = p.createExchange(req, resp);
        IWebSession session = baseExchange != null ? baseExchange.getSession() : null;
        boolean hasSessionAttributes = session != null && session.exists() && session.getAttributeCount() > 0;
        this.delegate = new ThymeleafCoreContext(locale, model, session, hasSessionAttributes);
        this.variablesViaExchange = variablesViaExchange;
        this.exchange = variablesViaExchange && baseExchange != null
                ? new ModelBackedWebExchange(baseExchange, model, session, hasSessionAttributes)
                : baseExchange;
    }

    @Override
    public IWebExchange getExchange() {
        return exchange;
    }

    @Override
    public Locale getLocale() {
        return delegate.getLocale();
    }

    @Override
    public boolean containsVariable(String name) {
        return delegate.containsVariable(name);
    }

    @Override
    public Set<String> getVariableNames() {
        return variablesViaExchange ? Collections.emptySet() : delegate.getVariableNames();
    }

    @Override
    public Object getVariable(String name) {
        return delegate.getVariable(name);
    }

    private static class ThymeleafCoreContext implements IContext {
        private final Locale locale;
        private final Map<String, ?> model;
        private final IWebSession session;
        private final boolean hasSessionAttributes;

        ThymeleafCoreContext(Locale locale, Map<String, ?> model, IWebSession session, boolean hasSessionAttributes) {
            this.locale = locale != null ? locale : Locale.getDefault();
            this.model = model;
            this.session = session;
            this.hasSessionAttributes = hasSessionAttributes;
        }

        /**
         * 变量查找：无会话时直接读 model，零复制；有会话时按需合并 session 属性，<b>model 优先</b>。
         * <p>
         * Thymeleaf 3.1 起 {@code #session}/{@code #request} 表达式对象被官方移除 （仅 {@link IWebExchange#getSession()} 等 API
         * 可用但不可直接从模板表达式调用）。为使模板仍能读取会话数据，这里将 session 属性作为上下文变量暴露； 同名时以 model 为准，避免覆盖控制器显式设置的值。
         * </p>
         */
        @Override
        public Locale getLocale() {
            return locale;
        }

        @Override
        public boolean containsVariable(String name) {
            return (model != null && model.containsKey(name))
                    || (hasSessionAttributes && session.containsAttribute(name));
        }

        @Override
        public Set<String> getVariableNames() {
            if (!hasSessionAttributes) {
                // 只读视图：Thymeleaf 仅遍历/查询，避免每请求复制一份 HashMap
                return model != null ? model.keySet() : Collections.emptySet();
            }
            int expectedSize = (model != null ? model.size() : 0) + session.getAttributeCount();
            Set<String> names = new LinkedHashSet<>(expectedSize);
            if (model != null) {
                names.addAll(model.keySet());
            }
            names.addAll(session.getAllAttributeNames());
            return names;
        }

        @Override
        public Object getVariable(String name) {
            if (model != null) {
                Object value = model.get(name);
                // 值为 null 时仍需 containsKey 区分「model 显式置空」与「model 未定义」
                if (value != null || model.containsKey(name)) {
                    return value;
                }
            }
            return hasSessionAttributes ? session.getAttributeValue(name) : null;
        }
    }

    /**
     * 以 model/session 为只读下层、引擎写入为覆盖层的 {@link IWebExchange}：
     * 引擎读取变量无需复制整张 map；写入（如 {@code th:with}/迭代变量）落到按需创建的 overlay。
     */
    private static final class ModelBackedWebExchange implements IWebExchange {

        private final IWebExchange delegate;
        private final Map<String, ?> model;
        private final IWebSession session;
        private final boolean hasSessionAttributes;
        private Map<String, Object> overlay;
        /** 显式 removeAttribute 的墓碑：取值为 null 且 containsAttribute 为 false。 */
        private static final Object REMOVED = new Object();

        ModelBackedWebExchange(IWebExchange delegate, Map<String, ?> model, IWebSession session,
                boolean hasSessionAttributes) {
            this.delegate = delegate;
            this.model = model;
            this.session = session;
            this.hasSessionAttributes = hasSessionAttributes;
        }

        @Override
        public IWebRequest getRequest() {
            return delegate.getRequest();
        }

        @Override
        public IWebSession getSession() {
            return delegate.getSession();
        }

        @Override
        public IWebApplication getApplication() {
            return delegate.getApplication();
        }

        @Override
        public boolean hasSession() {
            return delegate.hasSession();
        }

        @Override
        public Principal getPrincipal() {
            return delegate.getPrincipal();
        }

        @Override
        public Locale getLocale() {
            return delegate.getLocale();
        }

        @Override
        public String getContentType() {
            return delegate.getContentType();
        }

        @Override
        public String getCharacterEncoding() {
            return delegate.getCharacterEncoding();
        }

        @Override
        public boolean containsAttribute(String name) {
            if (overlay != null && overlay.containsKey(name)) {
                return overlay.get(name) != REMOVED;
            }
            if (model != null && model.containsKey(name)) {
                return true;
            }
            if (hasSessionAttributes && session.containsAttribute(name)) {
                return true;
            }
            return delegate.containsAttribute(name);
        }

        @Override
        public int getAttributeCount() {
            return getAllAttributeNames().size();
        }

        @Override
        public Set<String> getAllAttributeNames() {
            if (overlay == null && !hasSessionAttributes && (model == null || model.isEmpty())) {
                return delegate.getAllAttributeNames();
            }
            Set<String> names = new LinkedHashSet<>();
            names.addAll(delegate.getAllAttributeNames());
            if (model != null) {
                names.addAll(model.keySet());
            }
            if (hasSessionAttributes) {
                names.addAll(session.getAllAttributeNames());
            }
            if (overlay != null) {
                for (Map.Entry<String, Object> entry : overlay.entrySet()) {
                    if (entry.getValue() == REMOVED) {
                        names.remove(entry.getKey());
                    } else {
                        names.add(entry.getKey());
                    }
                }
            }
            return names;
        }

        @Override
        public Map<String, Object> getAttributeMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            for (String name : getAllAttributeNames()) {
                map.put(name, getAttributeValue(name));
            }
            return map;
        }

        @Override
        public Object getAttributeValue(String name) {
            if (overlay != null && overlay.containsKey(name)) {
                Object value = overlay.get(name);
                return value == REMOVED ? null : value;
            }
            if (model != null) {
                Object value = model.get(name);
                // model 显式置 null 时仍优先于 session/delegate
                if (value != null || model.containsKey(name)) {
                    return value;
                }
            }
            if (hasSessionAttributes && session.containsAttribute(name)) {
                return session.getAttributeValue(name);
            }
            return delegate.getAttributeValue(name);
        }

        @Override
        public void setAttributeValue(String name, Object value) {
            if (overlay == null) {
                overlay = new HashMap<>(4);
            }
            overlay.put(name, value);
        }

        @Override
        public void removeAttribute(String name) {
            if (overlay == null) {
                overlay = new HashMap<>(4);
            }
            overlay.put(name, REMOVED);
        }

        @Override
        public String transformURL(String url) {
            return delegate.transformURL(url);
        }
    }
}
