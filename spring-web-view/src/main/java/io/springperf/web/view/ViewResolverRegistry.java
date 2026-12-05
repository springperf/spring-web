package io.springperf.web.view;

import io.springperf.web.context.PropertiesConstant;
import io.springperf.web.context.WebComponentContainer;
import io.springperf.web.context.WebContext;
import io.springperf.web.core.mapping.MappingHandlerMethod;
import io.springperf.web.core.mapping.MappingRegistry;
import io.springperf.web.core.mapping.PathMappingContext;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.context.request.async.WebAsyncTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionStage;

@Slf4j
public class ViewResolverRegistry extends WebComponentContainer {

    private final List<ViewResolver> resolvers = new ArrayList<>();

    /** Accept 中的媒体类型 → 视图名后缀，由 WebMvcConfigurer.configureContentNegotiation 桥接注册。 */
    private final Map<MediaType, String> mediaTypeSuffixes = new LinkedHashMap<>();

    /** 注册媒体类型与视图名后缀的映射；后缀统一补前导点，避免调用方写法差异。 */
    public void registerMediaTypeSuffix(MediaType mediaType, String suffix) {
        if (mediaType == null || suffix == null || suffix.isEmpty()) {
            return;
        }
        mediaTypeSuffixes.put(mediaType, suffix.startsWith(".") ? suffix : "." + suffix);
    }

    @Override
    public void initWithWebContext(WebContext webContext) {
        super.initWithWebContext(webContext);
        registerWebComponent(ViewResolver.class);
    }

    @Override
    public void initComponentPhase1() throws Exception {
        super.initComponentPhase1();
        initRealComponentList(resolvers, ViewResolver.class);
    }

    @Override
    public void initComponentPhase3() throws Exception {
        super.initComponentPhase3();
        if (!hasViewResolvers()) {
            return;
        }
        if (!webContext.getProps().getBoolean(PropertiesConstant.CHECK_ON_STARTUP, true)) {
            return;
        }
        MappingRegistry mappingRegistry = webContext.getWebComponent(MappingRegistry.class);
        if (mappingRegistry == null) {
            return;
        }
        List<PathMappingContext> mappings = mappingRegistry.getMappingContextList();
        List<String> viewMethods = new ArrayList<>();
        for (PathMappingContext mapping : mappings) {
            if (isViewNameMethod(mapping.getMethod())
                    && !hasResponseBody(mapping.getMethod(), mapping.getUserClass())) {
                viewMethods.add(mapping.getUserClass().getSimpleName() + "#" + mapping.getMethod().getName());
            }
        }
        if (!viewMethods.isEmpty()) {
            log.info("View methods detected ({}): {}", viewMethods.size(), viewMethods);
        }
    }

    /**
     * 是否存在已启用的视图解析器。禁用（{@code spring.*.enabled=false}）的解析器不计入， 以便启动期 fail-fast 仍能发现「引入了视图模块但没有任何可用引擎」。
     */
    public boolean hasViewResolvers() {
        for (ViewResolver resolver : getWebComponents(ViewResolver.class)) {
            if (resolver.isEnabled()) {
                return true;
            }
        }
        return false;
    }

    public View resolve(String viewName, WebServerHttpRequest req) {
        if (viewName == null) {
            return null;
        }
        Locale locale = req != null ? req.getLocale() : Locale.getDefault();
        // 默认热路径不配置媒体类型后缀（或请求无 headers）：直接遍历解析器，不创建候选对象/列表，
        // 也不读取 Accept 头；既保持既有行为，也省掉每请求的协商临时对象。
        if (mediaTypeSuffixes.isEmpty() || req == null) {
            return resolveName(viewName, locale, req);
        }
        HttpHeaders headers = req.getHeaders();
        if (headers == null) {
            return resolveName(viewName, locale, req);
        }
        for (NegotiationCandidate candidate : candidates(viewName, headers)) {
            View view = resolveName(candidate.viewName, locale, req);
            if (view != null) {
                return candidate.mediaType == null ? view : new NegotiatedView(view, candidate.mediaType);
            }
        }
        return null;
    }

    private View resolveName(String viewName, Locale locale, WebServerHttpRequest req) {
        for (ViewResolver resolver : resolvers) {
            View view;
            try {
                view = resolver.resolveViewName(viewName, locale, req);
            } catch (Exception ex) {
                // 保留根因：模板语法错误/初始化失败不能被后续 resolver 的 null 掩盖成泛化 500
                throw new IllegalStateException(
                        "ViewResolver " + resolver.getClass().getName() + " failed to resolve view '" + viewName + "'",
                        ex);
            }
            if (view != null) {
                return view;
            }
        }
        return null;
    }

    /**
     * 按 Accept 优先级生成候选视图名：先试协商后缀，再回退原始视图名。不复制并排序 Accept 列表：注册项通常只有 1~3 个，给每个注册后缀挑出优先级最高的 Accept
     * 比整表排序更便宜，也省掉每次请求的临时集合。候选顺序沿用 Accept 的「特异性 → 质量值 → 原序」优先级，与整表排序结果一致。
     * <p>
     * 原始视图按 HTML 处理：客户端用 {@code text/html;q=0} 明确拒绝时不追加兜底候选，避免绕过 Accept 质量值。
     * </p>
     * <p>
     * 调用前提由 {@link #resolve} 保证：{@code mediaTypeSuffixes} 非空且请求携带 headers。
     * </p>
     */
    private List<NegotiationCandidate> candidates(String viewName, HttpHeaders headers) {
        List<MediaType> accepted = headers.getAccept();
        boolean rawAcceptable = rawViewAcceptable(accepted);
        List<NegotiationCandidate> negotiated = null;
        for (Map.Entry<MediaType, String> entry : mediaTypeSuffixes.entrySet()) {
            MediaType bestAccept = null;
            int bestIndex = -1;
            for (int i = 0, size = accepted.size(); i < size; i++) {
                MediaType accept = accepted.get(i);
                if (!usable(accept) || !accept.isCompatibleWith(entry.getKey())) {
                    continue;
                }
                if (bestAccept == null || compareAccept(accept, i, bestAccept, bestIndex) < 0) {
                    bestAccept = accept;
                    bestIndex = i;
                }
            }
            if (bestAccept != null) {
                if (negotiated == null) {
                    negotiated = new ArrayList<>(mediaTypeSuffixes.size() + 1);
                }
                negotiated.add(
                        new NegotiationCandidate(viewName + entry.getValue(), entry.getKey(), bestAccept, bestIndex));
            }
        }
        if (negotiated == null) {
            return rawAcceptable ? Collections.singletonList(new NegotiationCandidate(viewName, null))
                    : Collections.emptyList();
        }
        if (negotiated.size() > 1) {
            negotiated.sort(CANDIDATE_ORDER);
        }
        if (rawAcceptable) {
            negotiated.add(new NegotiationCandidate(viewName, null));
        }
        return negotiated;
    }

    /**
     * 原始视图名通常解析为 HTML 模板；只有显式 {@code text/html;q=0} 才算拒绝，通配符的 q=0 不算 （浏览器常带低优先级通配项）。
     */
    private static boolean rawViewAcceptable(List<MediaType> accepted) {
        for (MediaType mediaType : accepted) {
            if ("text".equalsIgnoreCase(mediaType.getType()) && "html".equalsIgnoreCase(mediaType.getSubtype())
                    && mediaType.getQualityValue() == 0.0) {
                return false;
            }
        }
        return true;
    }

    /** 通配符与 q=0 不代表客户端想要该表示：浏览器 Accept 常带低优先级通配项，参与匹配会让普通页面命中 xxx.json.html。 */
    private static boolean usable(MediaType accept) {
        return accept.getQualityValue() > 0.0 && !accept.isWildcardType() && !accept.isWildcardSubtype();
    }

    /** Accept 优先级：特异性高者优先，其次质量值高者，最后按 Accept 原序。 */
    private static int compareAccept(MediaType a, int indexA, MediaType b, int indexB) {
        // 4.1.x（Spring 7）移除了 MediaType.SPECIFICITY_COMPARATOR；本地 MediaTypeUtils 比较器带类型字母序兜底，
        // 直接用会让同特异性的 application/json 永远排在同质量的 application/xml 前面，破坏「特异性 → 质量值 → 原序」。
        // 这里只按 Spring 6 SpecificityComparator 的语义比较参数数量与通配符，同特异性交还给质量值/原序。
        int byParameters = Integer.compare(b.getParameters().size(), a.getParameters().size());
        if (byParameters != 0) {
            return byParameters;
        }
        if (a.isWildcardType() != b.isWildcardType()) {
            return a.isWildcardType() ? 1 : -1;
        }
        if (a.isWildcardSubtype() != b.isWildcardSubtype()) {
            return a.isWildcardSubtype() ? 1 : -1;
        }
        int byQuality = Double.compare(b.getQualityValue(), a.getQualityValue());
        if (byQuality != 0) {
            return byQuality;
        }
        return Integer.compare(indexA, indexB);
    }

    private static final Comparator<NegotiationCandidate> CANDIDATE_ORDER = (a, b) -> compareAccept(a.accept,
            a.acceptIndex, b.accept, b.acceptIndex);

    private static final class NegotiationCandidate {
        private final String viewName;
        private final MediaType mediaType;
        /** 命中该候选后缀的 Accept，仅用于候选间排序；回退候选为 {@code null}（不参与排序）。 */
        private final MediaType accept;
        private final int acceptIndex;

        private NegotiationCandidate(String viewName, MediaType mediaType) {
            this(viewName, mediaType, null, 0);
        }

        private NegotiationCandidate(String viewName, MediaType mediaType, MediaType accept, int acceptIndex) {
            this.viewName = viewName;
            this.mediaType = mediaType;
            this.accept = accept;
            this.acceptIndex = acceptIndex;
        }
    }

    /** 协商命中的视图用协商出的媒体类型覆盖默认 Content-Type，避免 JSON 模板仍以 text/html 返回。 */
    private static final class NegotiatedView implements View {
        private final View delegate;
        private final MediaType mediaType;

        private NegotiatedView(View delegate, MediaType mediaType) {
            this.delegate = delegate;
            this.mediaType = mediaType;
        }

        @Override
        public String getContentType() {
            return mediaType.toString();
        }

        @Override
        public void render(Map<String, ?> model, WebServerHttpRequest req, WebServerHttpResponse resp)
                throws Exception {
            delegate.render(model, req, resp);
        }
    }

    /**
     * 使所有已注册解析器的解析结果与模板引擎内部缓存失效，用于运行期新增/替换模板后主动刷新。
     * <p>
     * 取实时组件列表而非 Phase1 快照，运行期注册的 resolver 也能被覆盖。配置刷新不会重建模板引擎
     * （{@code spring.thymeleaf.*}、{@code spring.freemarker.*}、{@code spring.beetl.*} 属启动期固化配置）， 本方法只清缓存、不重建引擎。
     * </p>
     */
    public void invalidateViewCaches() {
        for (ViewResolver resolver : getWebComponents(ViewResolver.class)) {
            resolver.invalidateCache();
        }
    }

    public static boolean hasResponseBody(java.lang.reflect.Method method, Class<?> clazz) {
        return AnnotatedElementUtils.hasAnnotation(method, ResponseBody.class)
                || AnnotatedElementUtils.hasAnnotation(clazz, ResponseBody.class);
    }

    /**
     * 判定 handler 方法是否返回视图名：直接返回 String，或返回异步包装类型且内层泛型为 String。
     * <p>
     * 异步方法（如 {@code DeferredResult<String>}）的返回结果在异步派发后同样是 String 视图名， 必须像同步 String 方法一样标记，否则视图解析器不认领，字符串被当成普通响应体输出（200
     * 而非 302/渲染）。 外层是异步类型但内层泛型不是 String（如 {@code DeferredResult<User>}）时不算视图方法。
     * </p>
     */
    public static boolean isViewNameMethod(java.lang.reflect.Method method) {
        Class<?> returnType = method.getReturnType();
        if (returnType == String.class) {
            return true;
        }
        boolean asyncWrapper = DeferredResult.class.isAssignableFrom(returnType)
                || Callable.class.isAssignableFrom(returnType) || CompletionStage.class.isAssignableFrom(returnType)
                || WebAsyncTask.class.isAssignableFrom(returnType);
        if (!asyncWrapper) {
            return false;
        }
        Class<?> inner = ResolvableType.forMethodReturnType(method).getGeneric(0).resolve();
        return inner == String.class;
    }
}
