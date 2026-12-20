package io.springperf.web.util;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.springframework.http.server.PathContainer;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.PathMatcher;
import org.springframework.util.RouteMatcher;
import org.springframework.util.SimpleRouteMatcher;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import org.springframework.web.util.pattern.PathPatternRouteMatcher;
import org.springframework.web.util.pattern.PatternParseException;

import io.springperf.web.util.support.ContainmentResult;
import io.springperf.web.util.support.SegKind;
import io.springperf.web.util.support.Segment;

public class PathPatternUtils {

    private static final PathPatternParser PARSER = new PathPatternParser();

    /** 对外公开的 matcher 保持 Spring 原生 PathPatternRouteMatcher，其 route 可与其它原生实例兼容复用。 */
    private static final RouteMatcher PATTERN_ROUTE_MATCHER = new PathPatternRouteMatcher(PARSER);

    /**
     * 内部路由匹配专用：保持 PathPatternRouteMatcher 语义，但去掉每次 getPathPattern() 的
     * computeIfAbsent(parser::parse) 绑定方法引用分配，并复用内部 PathContainer 进行匹配。
     * 其产出的 FastRoute 仅与 getFastPatternRouteMatcher()/PathPatternRouter 内部配合使用。
     */
    private static final RouteMatcher FAST_PATTERN_ROUTE_MATCHER = new FastPatternRouteMatcher(PARSER);

    private static final PathMatcher MATCHER = new AntPathMatcher();

    private static final RouteMatcher PATH_ROUTE_MATCHER = new SimpleRouteMatcher(MATCHER);

    /**
     * 跨请求复用不可变解析结果：避免重复构建 DefaultPathContainer/DefaultPathSegment/解码子串。
     * 采用线程本地直接映射槽位：命中只读共享不可变 route；未命中（如高基数动态 ID）只覆盖槽位引用，
     * 不为每个唯一 path 创建 CHM Entry，避免动态路径场景反而增加分配；固定槽数保证内存有界。
     */
    private static final int MAX_CACHEABLE_PATH_LENGTH = 512;
    private static final int ROUTE_CACHE_SLOTS = 256;
    private static final int ROUTE_CACHE_MASK = ROUTE_CACHE_SLOTS - 1;
    private static final ThreadLocal<RouteCache> ROUTE_CACHE = ThreadLocal.withInitial(RouteCache::new);

    public static PathPatternParser getParser() {
        return PARSER;
    }

    /**
     * 解析请求路径为可复用的 {@link RouteMatcher.Route}。
     * <p>
     * 缓存对象是 Spring {@link PathPatternRouteMatcher#parseRoute(String)} 产出的不可变
     * {@code PathContainerRoute}（其内部 {@code PathContainer}、路径段与矩阵参数均不可修改），
     * 同路径跨请求只读共享；按 parser 的 pathOptions 隔离缓存，避免运行期配置变更读到旧结果。
     * 超长路径不缓存；解析异常不缓存。调用方不得依赖 route 对象身份，也不得修改 route 内部状态。
     * </p>
     */
    public static RouteMatcher.Route getPatternRoute(String path) {
        String targetPath = java.util.Objects.requireNonNull(path, "path");
        if (targetPath.isEmpty() || targetPath.length() > MAX_CACHEABLE_PATH_LENGTH) {
            return FAST_PATTERN_ROUTE_MATCHER.parseRoute(targetPath);
        }
        RouteCache cache = ROUTE_CACHE.get();
        PathContainer.Options options = PARSER.getPathOptions();
        if (cache.options != options) {
            cache.reset(options);
        }
        int slot = (targetPath.hashCode() ^ (targetPath.hashCode() >>> 16)) & ROUTE_CACHE_MASK;
        if (targetPath.equals(cache.paths[slot])) {
            return cache.routes[slot];
        }
        RouteMatcher.Route parsed = FAST_PATTERN_ROUTE_MATCHER.parseRoute(targetPath);
        cache.paths[slot] = targetPath;
        cache.routes[slot] = parsed;
        return parsed;
    }

    private static final class RouteCache {

        private final String[] paths = new String[ROUTE_CACHE_SLOTS];
        private final RouteMatcher.Route[] routes = new RouteMatcher.Route[ROUTE_CACHE_SLOTS];
        private PathContainer.Options options;

        private void reset(PathContainer.Options options) {
            Arrays.fill(paths, null);
            Arrays.fill(routes, null);
            this.options = options;
        }
    }

    public static PathMatcher getMatcher() {
        return MATCHER;
    }

    public static RouteMatcher getPatternRouteMatcher() {
        return PATTERN_ROUTE_MATCHER;
    }

    /**
     * 内部快速 matcher：仅供 {@code PathPatternRouter} 等内部高频路径使用。
     * 其 {@code parseRoute} 产出内部 FastRoute，不保证与外部原生 {@link PathPatternRouteMatcher} 互通；
     * 外部扩展请使用 {@link #getPatternRouteMatcher()}。
     */
    public static RouteMatcher getFastPatternRouteMatcher() {
        return FAST_PATTERN_ROUTE_MATCHER;
    }

    /**
     * 轻量 PathPatternRouteMatcher：使用自有 PathPattern 缓存避免每次绑定方法引用 lambda；
     * 同时短路既有 PathContainer，不做重复 route 断言。非本匹配器产出的 Route 仍委托父类，
     * 保持外部自行创建 PathPatternRouteMatcher 时的跨实例兼容性。
     */
    private static final class FastPatternRouteMatcher extends PathPatternRouteMatcher {

        private final PathPatternParser parser;
        private final ConcurrentMap<String, PathPattern> patterns = new ConcurrentHashMap<>();

        FastPatternRouteMatcher(PathPatternParser parser) {
            super(parser);
            this.parser = parser;
        }

        @Override
        public RouteMatcher.Route parseRoute(String routeValue) {
            return new FastRoute(PathContainer.parsePath(routeValue, parser.getPathOptions()));
        }

        @Override
        public boolean match(String pattern, RouteMatcher.Route route) {
            if (route instanceof FastRoute) {
                return getPattern(pattern).matches(((FastRoute) route).pathContainer);
            }
            return super.match(pattern, route);
        }

        @Override
        public Map<String, String> matchAndExtract(String pattern, RouteMatcher.Route route) {
            if (route instanceof FastRoute) {
                PathPattern.PathMatchInfo info = getPattern(pattern)
                        .matchAndExtract(((FastRoute) route).pathContainer);
                return info != null ? info.getUriVariables() : null;
            }
            return super.matchAndExtract(pattern, route);
        }

        @Override
        public boolean isPattern(String route) {
            return getPattern(route).hasPatternSyntax();
        }

        @Override
        public String combine(String pattern1, String pattern2) {
            return getPattern(pattern1).combine(getPattern(pattern2)).getPatternString();
        }

        @Override
        public Comparator<String> getPatternComparator(RouteMatcher.Route route) {
            return Comparator.comparing(this::getPattern);
        }

        private PathPattern getPattern(String pattern) {
            PathPattern cached = patterns.get(pattern);
            if (cached != null) {
                return cached;
            }
            PathPattern parsed = parser.parse(pattern);
            PathPattern existing = patterns.putIfAbsent(pattern, parsed);
            return existing != null ? existing : parsed;
        }

        private static final class FastRoute implements RouteMatcher.Route {

            private final PathContainer pathContainer;

            private FastRoute(PathContainer pathContainer) {
                this.pathContainer = pathContainer;
            }

            @Override
            public String value() {
                return pathContainer.value();
            }

            @Override
            public String toString() {
                return value();
            }
        }
    }

    public static RouteMatcher getPathRouteMatcher() {
        return PATH_ROUTE_MATCHER;
    }

    public static boolean supportPatternParse(String patternString) {
        try {
            // PathPatternParser.parse 要么返回非空 PathPattern，要么抛 PatternParseException（Spring 契约）
            PARSER.parse(patternString);
            return true;
        } catch (PatternParseException ex) {
            return false;
        }
    }

    public static ContainmentResult patternListContains(List<String> patternList, String pathRule) {
        boolean sawRuntime = false;
        for (String inc : patternList) {
            ContainmentResult r = patternContains(inc, pathRule);
            if (r == ContainmentResult.ALWAYS) {
                return ContainmentResult.ALWAYS;
            }
            if (r == ContainmentResult.RUNTIME) {
                sawRuntime = true;
            }
        }
        if (sawRuntime) {
            return ContainmentResult.RUNTIME;
        }
        // 所有 include 都 NEVER
        return ContainmentResult.NEVER;
    }

    public static ContainmentResult patternContains(String containerStr, String containeeStr) {
        List<Segment> container = Segment.parse(containerStr);
        List<Segment> containee = Segment.parse(containeeStr);
        return match(container, 0, containee, 0);
    }

    public static boolean pathHaveWildcard(String path) {
        return path.contains("*") || path.contains("?") || path.contains("{") || path.contains("}");
    }

    /**
     * 路径模式特异性比较，用于重叠通配符路由（如 {@code /user/{id}} 与 {@code /user/*}） 在构建期排序，使最精确的模式优先匹配（对齐 Spring AntPathMatcher 的主排序）。
     * <p>
     * 排序规则：{@code literal > {var} > * > **}，逐段比较；公共前缀相同时段数更少 （如 {@code /user} 对 {@code /user/**}）更精确。同特异性返回
     * 0，由稳定排序保持注册顺序。
     * </p>
     *
     * @return 负值表示 {@code p1} 更精确（应排前面），0 表示等价，正值表示 {@code p2} 更精确
     */
    public static int comparePathRuleSpecificity(String p1, String p2) {
        if (p1.equals(p2)) {
            return 0;
        }
        String[] s1 = p1.split("/");
        String[] s2 = p2.split("/");
        int min = Math.min(s1.length, s2.length);
        for (int i = 0; i < min; i++) {
            int a = segmentSpecificity(s1[i]);
            int b = segmentSpecificity(s2[i]);
            if (a != b) {
                return Integer.compare(b, a);
            }
        }
        // 公共前缀相同：段数更少的（更精确，如 /user 对 /user/**）排前面
        return Integer.compare(s1.length, s2.length);
    }

    private static int segmentSpecificity(String segment) {
        if ("**".equals(segment)) {
            return 0;
        }
        if ("*".equals(segment)) {
            return 1;
        }
        if (segment.startsWith("{") && segment.endsWith("}")) {
            return 2;
        }
        return 3;
    }

    /**
     * 判断两个路径模式是否确定不相交（没有请求路径能同时匹配二者）。
     * <p>
     * 仅在可编译期证明不相交时返回 {@code true}，否则保守返回 {@code false}。
     * </p>
     */
    /**
     * 三段式编译期推断：根据 mapping 的 pathRule 判断此 registration 是否适用。
     * <p>
     * 对应 {@link ContainmentResult}：ALWAYS — 确定包含；NEVER — 确定不包含；RUNTIME — 需运行时判断。
     * </p>
     */
    public static ContainmentResult matchPathRuleToCached(List<String> includePatterns, List<String> excludePatterns,
            String pathRule) {

        if (includePatterns.isEmpty() && excludePatterns.isEmpty()) {
            return ContainmentResult.ALWAYS;
        }
        ContainmentResult includeResult = patternListContains(includePatterns, pathRule);
        if (includePatterns.isEmpty()) {
            includeResult = ContainmentResult.ALWAYS;
        }
        if (includeResult == ContainmentResult.NEVER) {
            return ContainmentResult.NEVER;
        }

        ContainmentResult excludeResult = patternListContains(excludePatterns, pathRule);
        if (excludeResult == ContainmentResult.ALWAYS) {
            return ContainmentResult.NEVER;
        }
        if (includeResult == ContainmentResult.ALWAYS && excludeResult == ContainmentResult.NEVER) {
            if (excludePatterns.isEmpty()) {
                return ContainmentResult.ALWAYS;
            }
            boolean disjoint = excludePatterns.stream().allMatch(e -> patternsDisjoint(e, pathRule));
            if (disjoint) {
                return ContainmentResult.ALWAYS;
            }
            return ContainmentResult.RUNTIME;
        }
        return ContainmentResult.RUNTIME;
    }

    public static boolean patternsDisjoint(String p1, String p2) {
        List<Segment> s1 = Segment.parse(p1);
        List<Segment> s2 = Segment.parse(p2);
        return segmentsDisjoint(s1, 0, s2, 0);
    }

    private static boolean segmentsDisjoint(List<Segment> s1, int i, List<Segment> s2, int j) {
        while (i < s1.size() && j < s2.size()) {
            Segment a = s1.get(i);
            Segment b = s2.get(j);

            // MULTI_WILDCARD 可匹配任意段 → 无法证明不相交
            if (a.kind == SegKind.MULTI_WILDCARD || b.kind == SegKind.MULTI_WILDCARD) {
                return false;
            }

            // 同位置都是 LITERAL：值不同则确定不相交
            if (a.kind == SegKind.LITERAL && b.kind == SegKind.LITERAL) {
                if (!a.literal.equals(b.literal)) {
                    return true;
                }
                i++;
                j++;
                continue;
            }

            // LITERAL vs REGEX：字面量不匹配正则则不相交
            if (a.kind == SegKind.LITERAL && b.kind == SegKind.REGEX) {
                return !b.regex.matcher(a.literal).matches();
            }
            if (a.kind == SegKind.REGEX && b.kind == SegKind.LITERAL) {
                return !a.regex.matcher(b.literal).matches();
            }

            // 其他组合（含通配符）→ 可能相交
            return false;
        }

        // 剩余段检查：只有 LITERAL 则不同路径深度必然不相交
        while (i < s1.size()) {
            if (s1.get(i++).kind != SegKind.LITERAL)
                return false;
        }
        while (j < s2.size()) {
            if (s2.get(j++).kind != SegKind.LITERAL)
                return false;
        }
        return true;
    }

    private static ContainmentResult match(List<Segment> c, int i, List<Segment> e, int j) {

        ContainmentResult acc = ContainmentResult.ALWAYS;

        while (i < c.size() && j < e.size()) {
            Segment a = c.get(i);
            Segment b = e.get(j);

            if (a.kind == SegKind.MULTI_WILDCARD) {
                return matchMulti(c, i, e, j);
            }

            ContainmentResult r = segmentContains(a, b);
            if (r == ContainmentResult.NEVER) {
                return ContainmentResult.NEVER;
            }

            acc = ContainmentResult.and(acc, r);
            i++;
            j++;
        }

        // containee 剩余，container 已用完
        if (j < e.size()) {
            return ContainmentResult.NEVER;
        }

        // container 剩余
        while (i < c.size()) {
            Segment s = c.get(i++);
            if (s.kind == SegKind.MULTI_WILDCARD) {
                continue;
            }
            return ContainmentResult.NEVER;
        }

        return acc;
    }

    private static ContainmentResult matchMulti(List<Segment> c, int i, List<Segment> e, int j) {

        ContainmentResult acc = ContainmentResult.NEVER;

        // ** 匹配 0..n 个 segment
        for (int k = j; k <= e.size(); k++) {
            ContainmentResult r = match(c, i + 1, e, k);
            if (r == ContainmentResult.ALWAYS) {
                return ContainmentResult.ALWAYS;
            }
            if (r == ContainmentResult.RUNTIME) {
                acc = ContainmentResult.RUNTIME;
            }
        }
        return acc;
    }

    private static ContainmentResult segmentContains(Segment a, Segment b) {
        switch (a.kind) {
            case LITERAL:
                if (b.kind == SegKind.LITERAL) {
                    return a.literal.equals(b.literal) ? ContainmentResult.ALWAYS : ContainmentResult.NEVER;
                }
                return ContainmentResult.NEVER;

            case SINGLE_WILDCARD:
                if (b.kind == SegKind.MULTI_WILDCARD) {
                    return ContainmentResult.RUNTIME;
                }
                return ContainmentResult.ALWAYS;

            case REGEX:
                if (b.kind == SegKind.LITERAL) {
                    return a.regex.matcher(b.literal).matches() ? ContainmentResult.ALWAYS : ContainmentResult.NEVER;
                }
                return ContainmentResult.RUNTIME;

            default:
                return ContainmentResult.RUNTIME;
        }
    }

}
