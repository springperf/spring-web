package io.springperf.web.support.servlet.context;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterRegistration;
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * {@link FilterRegistration.Dynamic} 实现。
 * <p>
 * 只在 ServletContext 初始化窗口内登记；Phase3 由 {@code SupportWebFilterRegistry} 认领，转换成框架的 {@code WebFilterRegistration}，按
 * {@code isMatchAfter} 插到 filter 链首或链尾。
 * </p>
 * <p>
 * <b>所有写方法在窗口关闭后抛 {@link IllegalStateException}</b>（规范要求）：Phase3 之后 filter 链不再重建，晚到的映射 永远不会生效，必须显形而不是静默无效。
 * </p>
 * <p>
 * 支持 REQUEST / FORWARD / INCLUDE / ASYNC 派发类型；ERROR 因框架没有 ERROR 派发而直接抛
 * {@link UnsupportedOperationException}，而不是接受配置后给出错误生效范围。 映射按派发类型分别记录，{@code isMatchAfter=false} 按规范插到既有 filter 链之前。
 * </p>
 * <p>
 * ASYNC 映射的额外约束：本框架的 async 能力是全局开关，{@code setAsyncSupported} 不生效（见 {@link #setAsyncSupported(boolean)}），映射到 ASYNC 时会
 * WARN 一次，避免调用方误以为规范里的 per-filter 开关起了作用。
 * </p>
 */
@Slf4j
public class DynamicFilterRegistration implements FilterRegistration.Dynamic {

    private final String name;

    private final Filter filter;

    private final String className;

    private final PerfServletContext servletContext;

    private final Map<String, String> initParameters = new LinkedHashMap<>(4);

    /** 按派发类型与 isMatchAfter 分别记录 URL 映射：同一类型的多次 addMapping 可声明不同插入位置。 */
    private final Map<DispatcherType, Map<Boolean, Set<String>>> urlPatternsByTypeAndMatch = new EnumMap<>(
            DispatcherType.class);

    /** 按派发类型与 isMatchAfter 分别记录 servlet 名映射；Phase3 认领时展开成 URL pattern。 */
    private final Map<DispatcherType, Map<Boolean, Set<String>>> servletNamesByTypeAndMatch = new EnumMap<>(
            DispatcherType.class);

    /** 注册先后序号：ConcurrentHashMap 的遍历顺序不确定，链首/链尾插入必须按注册序才稳定。 */
    private final long registrationOrder;

    private volatile boolean claimed;

    DynamicFilterRegistration(String name, Filter filter, PerfServletContext servletContext, long registrationOrder) {
        this.name = name;
        this.filter = filter;
        this.className = filter.getClass().getName();
        this.servletContext = servletContext;
        this.registrationOrder = registrationOrder;
    }

    DynamicFilterRegistration(String name, Filter filter, PerfServletContext servletContext) {
        this(name, filter, servletContext, 0L);
    }

    @Override
    public void addMappingForUrlPatterns(EnumSet<DispatcherType> dispatcherTypes, boolean isMatchAfter,
            String... urlPatterns) {
        servletContext.requireRegistrationOpen("FilterRegistration.addMappingForUrlPatterns");
        Set<DispatcherType> types = resolveDispatcherTypes(dispatcherTypes);
        warnAsyncSupportedIsGlobal(types);
        if (urlPatterns == null || urlPatterns.length == 0) {
            throw new IllegalArgumentException("urlPatterns must not be null or empty");
        }
        for (String urlPattern : urlPatterns) {
            String pattern = DynamicServletRegistration.validatePattern(urlPattern);
            addMappings(urlPatternsByTypeAndMatch, types, isMatchAfter, pattern);
        }
    }

    @Override
    public void addMappingForServletNames(EnumSet<DispatcherType> dispatcherTypes, boolean isMatchAfter,
            String... servletNames) {
        servletContext.requireRegistrationOpen("FilterRegistration.addMappingForServletNames");
        Set<DispatcherType> types = resolveDispatcherTypes(dispatcherTypes);
        warnAsyncSupportedIsGlobal(types);
        if (servletNames == null || servletNames.length == 0) {
            throw new IllegalArgumentException("servletNames must not be null or empty");
        }
        for (String servletName : servletNames) {
            if (servletName == null || servletName.trim().isEmpty()) {
                throw new IllegalArgumentException("servletName must not be null or empty");
            }
            addMappings(servletNamesByTypeAndMatch, types, isMatchAfter, servletName.trim());
        }
    }

    @Override
    public Collection<String> getServletNameMappings() {
        Set<String> all = new LinkedHashSet<>();
        servletNamesByTypeAndMatch.values().forEach(byMatch -> byMatch.values().forEach(all::addAll));
        return Collections.unmodifiableSet(all);
    }

    @Override
    public Collection<String> getUrlPatternMappings() {
        Set<String> all = new LinkedHashSet<>();
        urlPatternsByTypeAndMatch.values().forEach(byMatch -> byMatch.values().forEach(all::addAll));
        return Collections.unmodifiableSet(all);
    }

    /** 按派发类型读取 URL 映射（忽略插入位置），供查询使用。 */
    public Map<DispatcherType, Set<String>> getUrlPatternsByType() {
        return flattenByType(urlPatternsByTypeAndMatch);
    }

    /** 按派发类型与 isMatchAfter 读取 URL 映射，供 Phase3 生成对应位置/类型的 filter 注册项。 */
    public Map<DispatcherType, Map<Boolean, Set<String>>> getUrlPatternsByTypeAndMatch() {
        return unmodifiableByTypeAndMatch(urlPatternsByTypeAndMatch);
    }

    /** 按派发类型与 isMatchAfter 读取 servlet 名映射，供 Phase3 展开成 URL pattern。 */
    public Map<DispatcherType, Map<Boolean, Set<String>>> getServletNamesByTypeAndMatch() {
        return unmodifiableByTypeAndMatch(servletNamesByTypeAndMatch);
    }

    private static void addMappings(Map<DispatcherType, Map<Boolean, Set<String>>> target, Set<DispatcherType> types,
            boolean matchAfter, String mapping) {
        for (DispatcherType type : types) {
            target.computeIfAbsent(type, key -> new LinkedHashMap<>(2))
                    .computeIfAbsent(matchAfter, key -> new LinkedHashSet<>(4)).add(mapping);
        }
    }

    private static Map<DispatcherType, Set<String>> flattenByType(
            Map<DispatcherType, Map<Boolean, Set<String>>> source) {
        Map<DispatcherType, Set<String>> byType = new EnumMap<>(DispatcherType.class);
        source.forEach((type, byMatch) -> {
            Set<String> all = new LinkedHashSet<>();
            byMatch.values().forEach(all::addAll);
            byType.put(type, all);
        });
        Map<DispatcherType, Set<String>> copy = new EnumMap<>(DispatcherType.class);
        byType.forEach((type, patterns) -> copy.put(type, Collections.unmodifiableSet(patterns)));
        return Collections.unmodifiableMap(copy);
    }

    private static Map<DispatcherType, Map<Boolean, Set<String>>> unmodifiableByTypeAndMatch(
            Map<DispatcherType, Map<Boolean, Set<String>>> source) {
        Map<DispatcherType, Map<Boolean, Set<String>>> copy = new EnumMap<>(DispatcherType.class);
        source.forEach((type, byMatch) -> {
            Map<Boolean, Set<String>> inner = new LinkedHashMap<>();
            byMatch.forEach(
                    (match, patterns) -> inner.put(match, Collections.unmodifiableSet(new LinkedHashSet<>(patterns))));
            copy.put(type, Collections.unmodifiableMap(inner));
        });
        return Collections.unmodifiableMap(copy);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getClassName() {
        return className;
    }

    @Override
    public boolean setInitParameter(String name, String value) {
        servletContext.requireRegistrationOpen("FilterRegistration.setInitParameter");
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Init parameter name must not be null or empty");
        }
        if (value == null) {
            throw new IllegalArgumentException("Init parameter value must not be null: " + name);
        }
        if (initParameters.containsKey(name)) {
            return false;
        }
        initParameters.put(name, value);
        return true;
    }

    @Override
    public String getInitParameter(String name) {
        return initParameters.get(name);
    }

    @Override
    public Set<String> setInitParameters(Map<String, String> initParameters) {
        servletContext.requireRegistrationOpen("FilterRegistration.setInitParameters");
        if (initParameters == null) {
            throw new IllegalArgumentException("initParameters must not be null");
        }
        Set<String> conflicts = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : initParameters.entrySet()) {
            if (!setInitParameter(entry.getKey(), entry.getValue())) {
                conflicts.add(entry.getKey());
            }
        }
        return conflicts.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(conflicts);
    }

    @Override
    public Map<String, String> getInitParameters() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(initParameters));
    }

    @Override
    public void setAsyncSupported(boolean isAsyncSupported) {
        servletContext.requireRegistrationOpen("FilterRegistration.setAsyncSupported");
        // async 支持在本框架是全局行为，per-filter 开关无法落地
        log.warn("Filter {} : setAsyncSupported({}) has no effect, async support is a global setting", name,
                isAsyncSupported);
    }

    /** null / 空集合按规范取 REQUEST；ERROR 无对应派发链路，其余类型原样接纳。 */
    private static Set<DispatcherType> resolveDispatcherTypes(EnumSet<DispatcherType> dispatcherTypes) {
        if (dispatcherTypes == null || dispatcherTypes.isEmpty()) {
            return EnumSet.of(DispatcherType.REQUEST);
        }
        if (dispatcherTypes.contains(DispatcherType.ERROR)) {
            throw new UnsupportedOperationException(
                    "DispatcherType.ERROR is not supported by this framework, got: " + dispatcherTypes);
        }
        return EnumSet.copyOf(dispatcherTypes);
    }

    /**
     * 映射到 ASYNC 时显式告警：规范用 {@code setAsyncSupported} 决定一个 filter 能否参与 ASYNC 派发，而本框架的 async 是全局开关。
     * <p>
     * 不告警的话，{@code setAsyncSupported(false)}（规范默认值）的 filter 会被静默地在 ASYNC 派发中调用——调用方按规范预期它会跳过， 但实际执行了，且没有任何痕迹。
     * </p>
     */
    private void warnAsyncSupportedIsGlobal(Set<DispatcherType> types) {
        if (types.contains(DispatcherType.ASYNC)) {
            log.warn(
                    "Filter '{}' is mapped to DispatcherType.ASYNC: async support is a global setting in this framework, "
                            + "so setAsyncSupported(false) does not prevent the ASYNC invocation",
                    name);
        }
    }

    /** 被登记的 filter 实例（{@code SupportWebFilterRegistry} 认领后包装成框架 filter）。 */
    public Filter getFilter() {
        return filter;
    }

    /** 注册序号，供认领时恢复注册顺序（见 {@link PerfServletContext#claimFilterRegistrations()}）。 */
    public long getRegistrationOrder() {
        return registrationOrder;
    }

    /** 原子认领：返回 true 表示本次调用方负责初始化 filter 并追加到链上。 */
    synchronized boolean markClaimedIfUnclaimed() {
        if (claimed) {
            return false;
        }
        claimed = true;
        return true;
    }
}
