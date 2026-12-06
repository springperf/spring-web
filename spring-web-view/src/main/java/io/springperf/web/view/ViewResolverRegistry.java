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

    /** 后缀规则快照：按 LinkedHashMap 注册顺序排列，请求热路径直接按下标访问，避免每请求遍历/迭代 Entry。 */
    private volatile MediaType[] suffixMediaTypes = new MediaType[0];
    private volatile String[] suffixValues = new String[0];

    /** 注册媒体类型与视图名后缀的映射；后缀统一补前导点，避免调用方写法差异。 */
    public void registerMediaTypeSuffix(MediaType mediaType, String suffix) {
        if (mediaType == null || suffix == null || suffix.isEmpty()) {
            return;
        }
        mediaTypeSuffixes.put(mediaType, suffix.startsWith(".") ? suffix : "." + suffix);
        rebuildSuffixArrays();
    }

    private void rebuildSuffixArrays() {
        int size = mediaTypeSuffixes.size();
        MediaType[] types = new MediaType[size];
        String[] values = new String[size];
        int i = 0;
        for (Map.Entry<MediaType, String> entry : mediaTypeSuffixes.entrySet()) {
            types[i] = entry.getKey();
            values[i] = entry.getValue();
            i++;
        }
        suffixMediaTypes = types;
        suffixValues = values;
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
        if (suffixMediaTypes.length == 0 || req == null) {
            return resolveName(viewName, locale, req);
        }
        HttpHeaders headers = req.getHeaders();
        if (headers == null) {
            return resolveName(viewName, locale, req);
        }
        return resolveNegotiated(viewName, locale, req, headers);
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
     * 协商视图解析：先按 Accept 优先级尝试已注册后缀，最后才回退原始视图名。
     * <p>
     * 不为每个后缀预先创建 {@code NegotiationCandidate}/列表/排序：用 {@code int[]} 记录每个后缀命中的最优 Accept
     * （仅至少有一个后缀命中时分配），每次挑出当前优先级最高的后缀，再拼接视图名并尝试解析；候选顺序与「特异性 →
     * 质量值 → Accept 原序」整表排序结果一致（同优先级时保持注册顺序）。原始视图的 {@code text/html;q=0} 兜底检查
     * 延后到协商候选全部未命中时，避免命中场景多做一次 Accept 扫描。
     * </p>
     */
    private View resolveNegotiated(String viewName, Locale locale, WebServerHttpRequest req, HttpHeaders headers) {
        List<MediaType> accepted = headers.getAccept();
        int suffixCount = suffixMediaTypes.length;
        int[] bestSlots = null;
        for (int suffixIndex = 0; suffixIndex < suffixCount; suffixIndex++) {
            MediaType suffixMediaType = suffixMediaTypes[suffixIndex];
            MediaType bestAccept = null;
            int bestIndex = -1;
            for (int i = 0, size = accepted.size(); i < size; i++) {
                MediaType accept = accepted.get(i);
                if (!usable(accept) || !accept.isCompatibleWith(suffixMediaType)) {
                    continue;
                }
                if (bestAccept == null || compareAccept(accept, i, bestAccept, bestIndex) < 0) {
                    bestAccept = accept;
                    bestIndex = i;
                }
            }
            if (bestAccept != null) {
                if (bestSlots == null) {
                    bestSlots = new int[suffixCount];
                }
                bestSlots[suffixIndex] = bestIndex + 1;
            }
        }
        if (bestSlots != null) {
            for (;;) {
                int chosen = -1;
                MediaType chosenAccept = null;
                int chosenIndex = -1;
                for (int suffixIndex = 0; suffixIndex < suffixCount; suffixIndex++) {
                    int encoded = bestSlots[suffixIndex];
                    if (encoded == 0) {
                        continue;
                    }
                    int acceptIndex = encoded - 1;
                    MediaType accept = accepted.get(acceptIndex);
                    if (chosen < 0 || compareAccept(accept, acceptIndex, chosenAccept, chosenIndex) < 0) {
                        chosen = suffixIndex;
                        chosenAccept = accept;
                        chosenIndex = acceptIndex;
                    }
                }
                if (chosen < 0) {
                    break;
                }
                bestSlots[chosen] = 0;
                View view = resolveName(viewName + suffixValues[chosen], locale, req);
                if (view != null) {
                    return new NegotiatedView(view, suffixMediaTypes[chosen]);
                }
            }
        }
        if (rawViewAcceptable(accepted)) {
            return resolveName(viewName, locale, req);
        }
        return null;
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
