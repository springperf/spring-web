package io.springperf.web.core.mapping.route;

import java.util.Arrays;
import java.util.Map;

import org.springframework.http.server.PathContainer;
import org.springframework.util.RouteMatcher;
import org.springframework.util.SimpleRouteMatcher;
import org.springframework.web.util.pattern.PathPatternParser;

import io.springperf.web.core.mapping.PathMappingContext;
import io.springperf.web.http.RequestAttribute;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.util.PathPatternUtils;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class PathPatternRouter implements Router {

    public static final RequestAttribute<Map<String, String>> URI_VARIABLE_MAP_ATTRIBUTE = (RequestAttribute) RequestAttribute
            .createAttribute(Map.class);

    protected static final RequestAttribute<RouteMatcher.Route> ROUTE_REQUEST_ATTRIBUTE = RequestAttribute
            .createAttribute(RouteMatcher.Route.class);

    public static Map<String, String> getUriVariableMap(WebServerHttpRequest req) {
        return req.getRequestContext().getAttribute(URI_VARIABLE_MAP_ATTRIBUTE);
    }

    private String pathRule;

    private Router simpleRouter;

    private RouteMatcher routeMatcher;

    private static final int MAX_CACHEABLE_MATCH_PATH_LENGTH = 512;
    private static final int MATCH_CACHE_SLOTS = 256;
    private static final int MATCH_CACHE_MASK = MATCH_CACHE_SLOTS - 1;
    private static final Object NO_MATCH = new Object();
    /**
     * 线程本地直接映射匹配缓存：固定 pathRule 下缓存 path → uriVariables/无匹配。
     * 不缓存 simpleRouter 的条件结果；槽位覆写不分配 Map Entry，避免动态路径缓存污染。
     */
    private static final ThreadLocal<MatchCache> MATCH_CACHE = ThreadLocal.withInitial(MatchCache::new);
    private final int matchCacheHash = System.identityHashCode(this);

    public PathPatternRouter(Router router) {
        this.simpleRouter = router;
        this.pathRule = router.getPathRule();
        initRouteMatcher();
    }

    @Override
    @SuppressWarnings("unchecked")
    public PathMappingContext route(WebServerHttpRequest req) {
        RouteMatcher.Route route = getRoute(req);
        Map<String, String> uriVariableMap;
        if (routeMatcher == PathPatternUtils.getFastPatternRouteMatcher()) {
            uriVariableMap = matchWithCache(route);
        } else {
            uriVariableMap = routeMatcher.matchAndExtract(pathRule, route);
        }
        if (uriVariableMap != null) {
            req.getRequestContext().setAttribute(URI_VARIABLE_MAP_ATTRIBUTE, uriVariableMap);
            return simpleRouter.route(req);
        }
        return null;
    }

    private Map<String, String> matchWithCache(RouteMatcher.Route route) {
        String path = route != null ? route.value() : null;
        if (path == null || path.length() > MAX_CACHEABLE_MATCH_PATH_LENGTH) {
            return routeMatcher.matchAndExtract(pathRule, route);
        }
        MatchCache cache = MATCH_CACHE.get();
        ensureMatchCacheConfigCurrent(cache);
        int slot = (path.hashCode() ^ matchCacheHash) & MATCH_CACHE_MASK;
        if (cache.routers[slot] == this && path.equals(cache.paths[slot])) {
            Object cached = cache.values[slot];
            return cached == NO_MATCH ? null : (Map<String, String>) cached;
        }
        Map<String, String> matched = routeMatcher.matchAndExtract(pathRule, route);
        cache.routers[slot] = this;
        cache.paths[slot] = path;
        cache.values[slot] = matched != null ? matched : NO_MATCH;
        return matched;
    }

    /** parser 配置若在运行期被修改，清空当前线程匹配槽位，避免旧 pathRule 解释继续命中。 */
    private static void ensureMatchCacheConfigCurrent(MatchCache cache) {
        PathPatternParser parser = PathPatternUtils.getParser();
        PathContainer.Options options = parser.getPathOptions();
        boolean caseSensitive = parser.isCaseSensitive();
        boolean optionalTrailingSeparator = parser.isMatchOptionalTrailingSeparator();
        if (cache.configInitialized && cache.pathOptions == options
                && cache.caseSensitive == caseSensitive
                && cache.optionalTrailingSeparator == optionalTrailingSeparator) {
            return;
        }
        Arrays.fill(cache.routers, null);
        Arrays.fill(cache.paths, null);
        Arrays.fill(cache.values, null);
        cache.pathOptions = options;
        cache.caseSensitive = caseSensitive;
        cache.optionalTrailingSeparator = optionalTrailingSeparator;
        cache.configInitialized = true;
    }

    private static final class MatchCache {

        private final PathPatternRouter[] routers = new PathPatternRouter[MATCH_CACHE_SLOTS];
        private final String[] paths = new String[MATCH_CACHE_SLOTS];
        private final Object[] values = new Object[MATCH_CACHE_SLOTS];
        private PathContainer.Options pathOptions;
        private boolean caseSensitive;
        private boolean optionalTrailingSeparator;
        private boolean configInitialized;
    }

    protected RouteMatcher.Route getRoute(WebServerHttpRequest req) {
        RouteMatcher.Route route = req.getRequestContext().getAttribute(ROUTE_REQUEST_ATTRIBUTE);
        if (route == null) {
            String path = req.getPath();
            if (routeMatcher instanceof SimpleRouteMatcher
                    || routeMatcher == PathPatternUtils.getFastPatternRouteMatcher()) {
                // Spring PathContainer 解析产物不可变，可按 path 跨请求复用；请求内仍由 ROUTE_REQUEST_ATTRIBUTE 去重
                route = PathPatternUtils.getPatternRoute(path);
            } else {
                // 自定义 RouteMatcher 可能有独立解析语义，不进入共享缓存
                route = routeMatcher.parseRoute(path);
            }
            req.getRequestContext().setAttribute(ROUTE_REQUEST_ATTRIBUTE, route);
        }
        return route;
    }

    @Override
    public String getPathRule() {
        return pathRule;
    }

    @Override
    public void add(PathMappingContext methodMappingContext) {
        simpleRouter.add(methodMappingContext);
    }

    @Override
    public void add(Router router) {
        simpleRouter.add(router);
    }

    protected void initRouteMatcher() {
        String pathRule = simpleRouter.getPathRule();
        if (PathPatternUtils.supportPatternParse(pathRule)) {
            routeMatcher = PathPatternUtils.getFastPatternRouteMatcher();
        } else {
            log.warn("PathPatternRouter not support pathRule : {}", pathRule);
            routeMatcher = PathPatternUtils.getPathRouteMatcher();
        }
    }

    protected Router getSimpleRouter() {
        return simpleRouter;
    }
}
