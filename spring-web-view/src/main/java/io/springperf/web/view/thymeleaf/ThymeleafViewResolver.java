package io.springperf.web.view.thymeleaf;

import io.springperf.web.context.BaseWebComponent;
import io.springperf.web.context.WebContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.view.DefaultWebExchangeProvider;
import io.springperf.web.view.View;
import io.springperf.web.view.ViewBodyWriter;
import io.springperf.web.view.ViewCache;
import io.springperf.web.view.ViewProperties;
import io.springperf.web.view.ViewResolver;
import io.springperf.web.view.WebExchangeProvider;
import org.springframework.core.io.ClassPathResource;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.context.IContext;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.util.ContentTypeUtils;

import java.io.Writer;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class ThymeleafViewResolver extends BaseWebComponent implements ViewResolver {

    private TemplateEngine templateEngine;
    private String prefix;
    private String suffix;
    private boolean cacheable;
    /** 模板文件的读取编码，不决定响应字符集。 */
    private String encoding;
    private String mode;
    private long cacheTtlMs = -1L;
    private boolean enabled = true;
    private int order = ViewProperties.THYMELEAF_ORDER_DEFAULT;
    private ViewCache viewCache = new ViewCache(true);
    /** 按 order 升序的 exchange provider 链；首个 supports() 为 true 者被使用。 */
    private List<WebExchangeProvider> exchangeProviders;

    @Override
    public void initWithWebContext(WebContext webContext) {
        super.initWithWebContext(webContext);
        this.prefix = ViewProperties.resolve(webContext.getProps(),
                ViewProperties.THYMELEAF_PREFIX, ViewProperties.THYMELEAF_PREFIX_DEFAULT);
        this.suffix = ViewProperties.resolve(webContext.getProps(),
                ViewProperties.THYMELEAF_SUFFIX, ViewProperties.THYMELEAF_SUFFIX_DEFAULT);
        this.cacheable = ViewProperties.resolveBoolean(webContext.getProps(),
                ViewProperties.THYMELEAF_CACHE, ViewProperties.THYMELEAF_CACHE_DEFAULT);
        this.mode = webContext.getProps().get(ViewProperties.THYMELEAF_MODE, ViewProperties.THYMELEAF_MODE_DEFAULT);
        this.cacheTtlMs = ViewProperties.resolveDurationMillis(webContext.getProps(),
                ViewProperties.THYMELEAF_CACHE_TTL, -1L);
        this.enabled = ViewProperties.resolveBoolean(webContext.getProps(), ViewProperties.THYMELEAF_ENABLED,
                ViewProperties.THYMELEAF_ENABLED_DEFAULT);
        this.encoding = webContext.getProps().get(ViewProperties.THYMELEAF_ENCODING,
                ViewProperties.THYMELEAF_ENCODING_DEFAULT);
        this.order = ViewProperties.resolveOrder(webContext.getProps(), ViewProperties.THYMELEAF_ORDER,
                ViewProperties.THYMELEAF_ORDER_DEFAULT);
        this.viewCache = new ViewCache(cacheable);
        // 确保默认 provider 已注册（getWebComponentWithDefault 会在缺失时注册并返回它），
        // 随后按 order 取全量 provider 列表（AnnotationAwareOrderComparator 已排序）。
        webContext.getWebComponentWithDefault(WebExchangeProvider.class, new DefaultWebExchangeProvider());
        this.exchangeProviders = webContext.getWebComponents(WebExchangeProvider.class);
        initEngine();
    }

    private void initEngine() {
        TemplateMode templateMode;
        String configured = mode != null && !mode.isEmpty() ? mode.toUpperCase(Locale.ROOT) : "HTML";
        try {
            templateMode = TemplateMode.valueOf(configured);
        } catch (IllegalArgumentException ex) {
            // 配置错误在启动期暴露，附合法取值，避免 IllegalArgumentException 无上下文
            throw new IllegalStateException("Invalid " + ViewProperties.THYMELEAF_MODE + ": '" + mode
                    + "' (expected HTML/XML/TEXT/JAVASCRIPT/CSS/RAW)", ex);
        }
        ClassLoaderTemplateResolver templateResolver = new ClassLoaderTemplateResolver();
        templateResolver.setPrefix(prefix);
        // suffix 完全由框架侧的 resolveResourceName 决定，引擎侧置空，避免二次拼接。
        // 若这里也配 suffix，非标准扩展名（如 .tpl）会被 Thymeleaf 判定为「无识别扩展名」再拼一次，
        // 造成存在性检查命中 home.tpl、实际渲染却找 home.tpl.tpl 的不一致。
        templateResolver.setSuffix("");
        templateResolver.setTemplateMode(templateMode);
        templateResolver.setCacheable(cacheable);
        if (cacheTtlMs > 0) {
            templateResolver.setCacheTTLMs(cacheTtlMs);
        }
        templateResolver.setCharacterEncoding(encoding);
        this.templateEngine = new TemplateEngine();
        templateEngine.setTemplateResolver(templateResolver);
    }

    /**
     * 按 order 选择第一个支持当前请求的 exchange provider；无匹配时退回默认实现。
     * 包可见以便同包测试直接验证真实选择逻辑。
     */
    WebExchangeProvider selectProvider(WebServerHttpRequest req) {
        List<WebExchangeProvider> providers = this.exchangeProviders;
        if (providers != null) {
            for (WebExchangeProvider provider : providers) {
                if (provider.supports(req)) {
                    return provider;
                }
            }
        }
        return new DefaultWebExchangeProvider();
    }

    @Override
    public View resolveViewName(String viewName, Locale locale, WebServerHttpRequest req) throws Exception {
        if (!enabled) {
            return null;
        }
        return viewCache.resolve(viewName, name -> {
            String resourceName = resolveResourceName(name);
            if (!new ClassPathResource(prefix + resourceName).exists()) {
                return null;
            }
            // 传已确定扩展名的资源名：引擎遇到可识别扩展名不会再拼 suffix，检查与渲染必然指向同一文件；
            // 2.7.x 保留按 spring.thymeleaf.encoding 决定响应字符集，故继续把 encoding 传入 View。
            return new ThymeleafView(templateEngine, resourceName, encoding, this);
        });
    }

    /**
     * 算出完整资源名：视图名已带可识别扩展名时原样使用，否则补配置后缀。可识别扩展名集合取自 Thymeleaf 自身的
     * {@link ContentTypeUtils#hasRecognizedFileExtension}，不重复维护，避免升级后两套口径漂移。
     * <p>
     * 引擎侧 suffix 已置空，这里返回的名字就是最终资源名，存在性检查与实际渲染必然指向同一文件。
     * </p>
     */
    private String resolveResourceName(String viewName) {
        return ContentTypeUtils.hasRecognizedFileExtension(viewName) ? viewName
                : ViewProperties.withSuffix(viewName, suffix);
    }

    @Override
    public int getOrder() {
        return order;
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public void invalidateCache() {
        viewCache.invalidate();
        // 解析结果缓存之外，TemplateEngine 仍持有已解析模板；不清则运行期替换的模板不会生效
        if (templateEngine != null) {
            templateEngine.clearTemplateCache();
        }
    }

    private static class ThymeleafView implements View {
        private final TemplateEngine engine;
        private final String viewName;
        private final String encoding;
        private final ThymeleafViewResolver resolver;

        ThymeleafView(TemplateEngine engine, String viewName, String encoding, ThymeleafViewResolver resolver) {
            this.engine = engine;
            this.viewName = viewName;
            this.encoding = encoding;
            this.resolver = resolver;
        }

        @Override
        public void render(Map<String, ?> model, WebServerHttpRequest req, WebServerHttpResponse resp) throws Exception {
            Locale locale = req.getLocale();
            WebExchangeProvider provider = resolver.selectProvider(req);
            ThymeleafWebContext webContext = new ThymeleafWebContext(model, locale, req, resp, provider);
            // Thymeleaf 3.0 的 WebEngineContext 构造期要求 request 非空（"Request cannot be null"）；
            // 原生场景（仅 spring-web，无 servlet 桥接）下 provider 不提供 servlet 对象，此时退回
            // 非 web 的 IContext：变量 / Locale / 区域照常，仅 #request / #session 与 context-path
            // 感知的 @{...} 不可用——原生场景本就没有 servlet 容器，语义一致。
            IContext context = webContext.getRequest() != null
                    ? webContext
                    : new Context(webContext.getLocale(), copyVariables(model));
            Charset charset = resp.getCharacterEncoding() != null ? resp.getCharacterEncoding() : Charset.forName(encoding);
            try (Writer writer = ViewBodyWriter.wrap(resp.getBody(), charset)) {
                engine.process(viewName, context, writer);
                writer.flush();
            }
        }

        private static Map<String, Object> copyVariables(Map<String, ?> model) {
            return model != null ? new LinkedHashMap<>(model) : Collections.emptyMap();
        }
    }
}
