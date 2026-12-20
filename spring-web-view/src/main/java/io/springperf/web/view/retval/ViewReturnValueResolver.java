package io.springperf.web.view.retval;

import io.springperf.web.context.BaseWebComponent;
import io.springperf.web.context.WebContext;
import io.springperf.web.core.mapping.MappingCacheKey;
import io.springperf.web.core.mapping.MappingHandlerMethod;
import io.springperf.web.core.mapping.MappingRegistry;
import io.springperf.web.core.mapping.PathMappingContext;
import io.springperf.web.core.retval.ReturnValueResolver;
import io.springperf.web.core.model.ModelContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.view.ForwardView;
import io.springperf.web.view.RedirectView;
import io.springperf.web.view.View;
import io.springperf.web.view.ViewProperties;
import io.springperf.web.view.ViewResolverRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Slf4j
public class ViewReturnValueResolver extends BaseWebComponent implements ReturnValueResolver {

    private static final MappingCacheKey<Boolean> VIEW_NAME_KEY = MappingCacheKey.createMethodCacheKey(Boolean.class);

    /** Content-Type 由自定义 View 提供时可能来自外部输入，缓存设上限，超限整体清空。 */
    private static final int MAX_MEDIA_TYPE_CACHE_SIZE = 64;
    private static final ConcurrentMap<String, MediaType> MEDIA_TYPE_CACHE = new ConcurrentHashMap<>();
    /** 默认 text/html Content-Type 缓存（UTF-8 预热）：Thymeleaf/Beetl 每渲染避免重新拼接 charset 字符串。 */
    private static final int MAX_DEFAULT_CONTENT_TYPE_CACHE_SIZE = 8;
    private static final String DEFAULT_HTML_CONTENT_TYPE_UTF8 = "text/html;charset=UTF-8";
    private static final ConcurrentMap<Charset, String> DEFAULT_HTML_CONTENT_TYPE_CACHE = new ConcurrentHashMap<>();
    static {
        DEFAULT_HTML_CONTENT_TYPE_CACHE.put(StandardCharsets.UTF_8, DEFAULT_HTML_CONTENT_TYPE_UTF8);
    }

    /** redirect: / forward: 目标通常稳定但可能含动态路径，缓存设上限。 */
    private static final int MAX_SPECIAL_VIEW_CACHE_SIZE = 256;

    private final ConcurrentMap<String, RedirectView> redirectViews = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, ForwardView> forwardViews = new ConcurrentHashMap<>();

    private ViewResolverRegistry viewResolverRegistry;

    @Override
    public void initWithWebContext(WebContext webContext) {
        super.initWithWebContext(webContext);
        viewResolverRegistry = webContext.getWebComponentWithDefault(ViewResolverRegistry.class,
                new ViewResolverRegistry());
    }

    @Override
    public void initComponentPhase2() throws Exception {
        super.initComponentPhase2();
        MappingRegistry mappingRegistry = webContext.getWebComponent(MappingRegistry.class);
        if (mappingRegistry == null) {
            return;
        }
        // 注册表查询会分配并排序列表，启动期只取一次
        boolean hasResolvers = viewResolverRegistry.hasViewResolvers();
        List<String> unresolvedViewMethods = new ArrayList<>();
        for (PathMappingContext mapping : mappingRegistry.getMappingContextList()) {
            if (!ViewResolverRegistry.isViewNameMethod(mapping.getMethod())) {
                continue;
            }
            if (ViewResolverRegistry.hasResponseBody(mapping.getMethod(), mapping.getUserClass())) {
                continue;
            }
            mapping.set(VIEW_NAME_KEY, Boolean.TRUE);
            if (!hasResolvers) {
                unresolvedViewMethods.add(mapping.getUserClass().getSimpleName() + "#" + mapping.getMethod().getName());
            }
        }
        if (!unresolvedViewMethods.isEmpty() && !hasResolvers) {
            // 显式 engine=none：redirect:/forward: 场景无需模板引擎，跳过 fail-fast
            if (isViewEngineDisabled()) {
                log.warn(
                        "spring.web.view.engine=none configured, but {} view-name method(s) "
                                + "exist and will only support redirect:/forward: view names: {}",
                        unresolvedViewMethods.size(), unresolvedViewMethods);
            } else {
                throw new IllegalStateException("View methods detected but no ViewResolver registered. "
                        + "Add a template engine dependency (thymeleaf/freemarker) to the project, "
                        + "or set spring.web.view.engine=none if only redirect:/forward: is used. "
                        + "Affected methods: " + unresolvedViewMethods);
            }
        }
    }

    /**
     * 是否显式禁用了全部内置模板引擎（{@code spring.web.view.engine=none}）。
     * <p>
     * 此时仅支持 {@code redirect:} / {@code forward:} 视图名，无模板引擎时不应触发 fail-fast。 配置取值的合法性由
     * {@link ViewProperties#parseEngines(String)} 统一校验。
     * </p>
     */
    private boolean isViewEngineDisabled() {
        return ViewProperties
                .parseEngines(webContext.getProps().get(ViewProperties.ENGINE, ViewProperties.ENGINE_DEFAULT))
                .contains(ViewProperties.ENGINE_NONE);
    }

    @Override
    public boolean supportsReturnType(MethodParameter returnType, MappingHandlerMethod mappingContext) {
        return Boolean.TRUE.equals(mappingContext.get(VIEW_NAME_KEY));
    }

    @Override
    public boolean supportsReturnValue(Object returnValue, WebServerHttpRequest req, WebServerHttpResponse resp) {
        if (!(returnValue instanceof String)) {
            return false;
        }
        PathMappingContext ctx = PathMappingContext.get(req);
        // 包括 redirect: —— @RestController/@ResponseBody 方法返回 "redirect:/x" 字符串时
        // 应作为 JSON 文本输出，而非被劫持成 302（Spring MVC 行为）
        return ctx != null && Boolean.TRUE.equals(ctx.get(VIEW_NAME_KEY));
    }

    @Override
    public void resolveReturnValue(Object returnValue, MethodParameter returnType, WebServerHttpRequest req,
            WebServerHttpResponse resp) throws Exception {
        String viewName = (String) returnValue;
        View view = resolveView(viewName, req, resp);
        if (view == null) {
            // 视图名无法解析：抛异常交 ExceptionRegistry → 500（含错误上下文），
            // 而非静默返回 200 + 空白 body
            throw new IllegalArgumentException("Unable to resolve view name '" + viewName
                    + "' with any registered ViewResolver (thymeleaf/freemarker/beetl/jsp)");
        }
        applyContentType(view, resp);
        renderView(view, ModelContext.getOrCreate(req), req, resp);
    }

    /**
     * 视图响应的 Content-Type 与响应编码由这里统一决定：View 提供 Content-Type 时保留其媒体类型与参数， 自带 charset 时同步到响应编码；未带 charset 时把响应实际编码补进
     * Content-Type，保证 Writer 写出的字节 与响应头声明一致。未提供 Content-Type 则回退 {@code text/html} + 响应编码。重定向无响应体，不设置 Content-Type。
     * <p>
     * 供 {@code ModelAndViewReturnValueResolver} 与 {@code ViewControllerInvoker} 复用， 避免两条链路各写一套导致头与字节编码错配。
     * </p>
     */
    public static void applyContentType(View view, WebServerHttpResponse resp) {
        HttpHeaders headers = resp.getHeaders();
        // redirect/forward 都没有自己的响应体，Content-Type 由目标响应决定
        if (view instanceof RedirectView || view instanceof ForwardView) {
            headers.remove(HttpHeaders.CONTENT_TYPE);
            return;
        }
        String contentType = view.getContentType();
        if (contentType == null || contentType.isEmpty()) {
            Charset charset = resp.getCharacterEncoding() != null ? resp.getCharacterEncoding()
                    : StandardCharsets.UTF_8;
            contentType = defaultHtmlContentType(charset);
        } else {
            Charset charset = parseContentType(contentType).getCharset();
            if (charset != null) {
                resp.setCharacterEncoding(charset);
            } else {
                // 头未声明 charset 时浏览器会按自身默认编码解析，而 Writer 用的是 resp 编码，两者会错配
                Charset responseCharset = resp.getCharacterEncoding() != null ? resp.getCharacterEncoding()
                        : StandardCharsets.UTF_8;
                resp.setCharacterEncoding(responseCharset);
                contentType = contentType + ";charset=" + responseCharset.name();
            }
        }
        headers.set(HttpHeaders.CONTENT_TYPE, contentType);
    }

    /**
     * 默认 text/html Content-Type：按 Charset 缓存，避免 Thymeleaf/Beetl（未配置 Content-Type）每渲染 拼接
     * {@code "text/html;charset=" + charset.name()} 的 String/byte[] 分配。缓存设小上限防任意 Charset 膨胀。
     */
    private static String defaultHtmlContentType(Charset charset) {
        String cached = DEFAULT_HTML_CONTENT_TYPE_CACHE.get(charset);
        if (cached != null) {
            return cached;
        }
        String created = "text/html;charset=" + charset.name();
        if (DEFAULT_HTML_CONTENT_TYPE_CACHE.size() >= MAX_DEFAULT_CONTENT_TYPE_CACHE_SIZE) {
            DEFAULT_HTML_CONTENT_TYPE_CACHE.clear();
            DEFAULT_HTML_CONTENT_TYPE_CACHE.put(StandardCharsets.UTF_8, DEFAULT_HTML_CONTENT_TYPE_UTF8);
        }
        String existing = DEFAULT_HTML_CONTENT_TYPE_CACHE.putIfAbsent(charset, created);
        return existing != null ? existing : created;
    }

    /**
     * 解析并缓存 Content-Type：FreeMarker/Beetl 的默认值固定，原本每个请求都要重新解析。 非法值仍按 {@link MediaType#parseMediaType(String)}
     * 的语义抛异常，不缓存失败结果。
     */
    private static MediaType parseContentType(String contentType) {
        MediaType cached = MEDIA_TYPE_CACHE.get(contentType);
        if (cached != null) {
            return cached;
        }
        MediaType parsed = MediaType.parseMediaType(contentType);
        if (MEDIA_TYPE_CACHE.size() >= MAX_MEDIA_TYPE_CACHE_SIZE) {
            MEDIA_TYPE_CACHE.clear();
        }
        MediaType existing = MEDIA_TYPE_CACHE.putIfAbsent(contentType, parsed);
        return existing != null ? existing : parsed;
    }

    /**
     * 视图统一渲染入口：渲染成功后才标记响应已处理；渲染失败时丢弃缓冲区里的半截页面。
     * <p>
     * 模板引擎直接向响应体输出流写入，中途抛异常时缓冲区已留有部分 HTML。若响应已被标记为 handled，异常链路的错误响应会因 {@code setHandled()} 失败而被放弃，客户端收到 200 加半截页面；
     * 异常处理器返回的错误页则会拼接在半截页面之后（该路径不清缓冲区）。因此失败时必须清空缓冲， 且不能提前置位 handled。
     * </p>
     */
    public static void renderView(View view, Map<String, ?> model, WebServerHttpRequest req, WebServerHttpResponse resp)
            throws Exception {
        try {
            view.render(model, req, resp);
        } catch (Exception | Error ex) {
            resp.resetBuffer();
            throw ex;
        }
        resp.setHandled();
    }

    @Override
    public int getOrder() {
        return Integer.MAX_VALUE - 200;
    }

    /** 包可见以便同包测试直接验证 redirect 视图复用，不必绕过公开渲染路径。 */
    View resolveView(String viewName, WebServerHttpRequest req, WebServerHttpResponse resp) {
        if (viewName.startsWith("redirect:")) {
            RedirectView cached = redirectViews.get(viewName);
            if (cached != null) {
                return cached;
            }
            RedirectView created = new RedirectView(viewName.substring(9));
            if (redirectViews.size() >= MAX_SPECIAL_VIEW_CACHE_SIZE) {
                redirectViews.clear();
            }
            RedirectView existing = redirectViews.putIfAbsent(viewName, created);
            return existing != null ? existing : created;
        }
        if (viewName.startsWith("forward:")) {
            ForwardView cached = forwardViews.get(viewName);
            if (cached != null) {
                return cached;
            }
            ForwardView created = new ForwardView(viewName.substring(8));
            if (forwardViews.size() >= MAX_SPECIAL_VIEW_CACHE_SIZE) {
                forwardViews.clear();
            }
            ForwardView existing = forwardViews.putIfAbsent(viewName, created);
            return existing != null ? existing : created;
        }
        return viewResolverRegistry.resolve(viewName, req);
    }
}
