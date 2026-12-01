package io.springperf.web.support.servlet.filter;

import io.springperf.web.core.DispatcherHandler;
import io.springperf.web.core.filter.DispatcherType;
import io.springperf.web.core.filter.WebFilterRegistration;
import io.springperf.web.core.filter.WebFilterRegistry;
import io.springperf.web.support.servlet.context.DynamicFilterRegistration;
import io.springperf.web.support.servlet.context.PerfServletContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.AnnotatedElementUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Slf4j
public class SupportWebFilterRegistry extends WebFilterRegistry {

    public SupportWebFilterRegistry(DispatcherHandler dispatcherHandler) {
        super(dispatcherHandler);
        autoRegisterWebComponent(jakarta.servlet.Filter.class, filter -> {
            FilterWrapper wrapper = new FilterWrapper(filter);
            applyAnnotatedDispatcherTypes(filter, wrapper);
            WebFilterRegistration registration = wrapFilterToRegistration(wrapper);
            String[] patterns = resolveUrlPatterns(filter);
            if (patterns.length > 0) {
                registration.addPathPatterns(patterns);
            }
            return registration;
        });
    }

    @Override
    public void initComponentPhase3() throws Exception {
        super.initComponentPhase3();
        appendDynamicFilterRegistrations();
    }

    /**
     * 认领 ServletContext 初始化窗口内 {@code addFilter} 的登记项，包装后按 {@code isMatchAfter} 插到链首或链尾。
     * <p>
     * 必须在 {@code super.initComponentPhase3()} 之后执行：父类会清空并重建 {@code registrations}，先追加会被冲掉。
     * </p>
     * <p>
     * 组件名用注册名本身：它同时是 {@code FilterConfig#getFilterName()} 的返回值，规范要求返回注册名（加前缀会污染 用户代码里的按名查找）。动态 filter 的 wrapper
     * 不进容器，不参与容器的按名去重。
     * </p>
     */
    private void appendDynamicFilterRegistrations() {
        PerfServletContext servletContext = getWebContext().getWebComponent(PerfServletContext.class);
        if (servletContext == null) {
            return;
        }
        List<DynamicFilterRegistration> dynamicRegistrations = servletContext.claimFilterRegistrations();
        if (dynamicRegistrations.isEmpty()) {
            return;
        }
        List<WebFilterRegistration> beforeRegistrations = new ArrayList<>();
        List<WebFilterRegistration> afterRegistrations = new ArrayList<>();
        int appended = 0;
        for (DynamicFilterRegistration dynamic : dynamicRegistrations) {
            Map<jakarta.servlet.DispatcherType, Map<Boolean, Set<String>>> patternsByTypeAndMatch = dynamic
                    .getUrlPatternsByTypeAndMatch();
            Map<jakarta.servlet.DispatcherType, Map<Boolean, Set<String>>> namesByTypeAndMatch = dynamic
                    .getServletNamesByTypeAndMatch();
            Set<jakarta.servlet.DispatcherType> types = new LinkedHashSet<>(patternsByTypeAndMatch.keySet());
            types.addAll(namesByTypeAndMatch.keySet());
            if (types.isEmpty()) {
                // 规范允许先 addFilter 再 addMapping；但窗口结束时仍无映射，这个 filter 永远不会被调用
                log.warn("Filter '{}' has no url-pattern mapping, it will not be applied to any request",
                        dynamic.getName());
                continue;
            }
            FilterWrapper initWrapper = new FilterWrapper(dynamic.getFilter(), dynamic.getName(),
                    dynamic.getInitParameters());
            // 动态 filter 的 init-param 只有走 init 才能生效（bean filter 的 init 由框架另行处理）。
            // init 只做一次：底层 jakarta Filter 实例是同一个，重复 init 会触发它内部的初始化副作用。
            initWrapper.initWithWebContext(getWebContext());
            // 框架异步结果链专用视图的 pattern 取所有派发类型映射的并集：
            // 不依赖 types 的遍历顺序，且 REQUEST-only / ASYNC 声明都按各自路径参与结果写回。
            Set<String> asyncResultPatterns = new LinkedHashSet<>();
            boolean asyncResultBefore = false;
            boolean asyncResultAfter = false;
            for (jakarta.servlet.DispatcherType servletType : types) {
                Map<Boolean, Set<String>> patternsByMatch = patternsByTypeAndMatch.get(servletType);
                Map<Boolean, Set<String>> namesByMatch = namesByTypeAndMatch.get(servletType);
                // 同一 filter 在同一派发类型下的多次 addMapping 必须合并成【一条】链项：
                // 链项按 pattern 逐条匹配，拆成多条会让一次请求命中同一 filter 多次
                // （Servlet 规范：一个 filter 实例在每个请求的每个派发类型上只调用一次）。
                Set<Boolean> matchAfterValues = new LinkedHashSet<>();
                if (patternsByMatch != null) {
                    matchAfterValues.addAll(patternsByMatch.keySet());
                }
                if (namesByMatch != null) {
                    matchAfterValues.addAll(namesByMatch.keySet());
                }
                Set<String> mergedPatterns = new LinkedHashSet<>();
                for (boolean matchAfter : matchAfterValues) {
                    if (patternsByMatch != null) {
                        mergedPatterns.addAll(patternsByMatch.getOrDefault(matchAfter, Collections.emptySet()));
                    }
                    if (namesByMatch == null) {
                        continue;
                    }
                    for (String servletName : namesByMatch.getOrDefault(matchAfter, Collections.emptySet())) {
                        jakarta.servlet.ServletRegistration servletRegistration = servletContext
                                .getServletRegistration(servletName);
                        if (servletRegistration == null) {
                            // 引用尚未注册的 servlet：按 Servlet 规范不阻断启动，但这个映射永远不会命中
                            log.warn("Filter '{}' maps servlet name '{}' that has no registration; mapping ignored",
                                    dynamic.getName(), servletName);
                            continue;
                        }
                        mergedPatterns.addAll(servletRegistration.getMappings());
                    }
                }
                if (mergedPatterns.isEmpty()) {
                    continue;
                }
                // 同一 filter 在同类型下混用 isMatchAfter=两边时无法同时满足两侧位置：
                // 合并为一条并取链首（更保守），显式 WARN 而不是静默取一侧。
                boolean effectiveMatchAfter = !matchAfterValues.contains(false);
                asyncResultPatterns.addAll(mergedPatterns);
                asyncResultBefore |= !effectiveMatchAfter;
                asyncResultAfter |= effectiveMatchAfter;
                if (!effectiveMatchAfter && matchAfterValues.contains(true)) {
                    log.warn(
                            "Filter '{}' declares both isMatchAfter=false and true for dispatcher type {}; "
                                    + "mappings are merged into one chain entry placed before the existing chain",
                            dynamic.getName(), servletType);
                }
                // 每个派发类型一个视图：类型开关落在 WebFilter 上（不再是 registration 状态），
                // 视图共享底层 jakarta Filter 实例，但各自声明自己的派发类型与路径模式。
                FilterWrapper view = new FilterWrapper(dynamic.getFilter(), dynamic.getName(),
                        dynamic.getInitParameters());
                view.setDispatcherTypes(Collections.singleton(toCoreType(servletType)));
                // 派发类型视图只负责 Servlet 派发链；框架异步结果链由下方专用视图统一承担，避免同一实例执行多次。
                view.setAsyncResultDispatchEnabled(false);
                WebFilterRegistration registration = wrapFilterToRegistration(view);
                registration.addPathPatterns(mergedPatterns.toArray(new String[0]));
                // 分组收集：claimFilterRegistrations 已按注册序返回，同组插入时保留该顺序
                if (effectiveMatchAfter) {
                    afterRegistrations.add(registration);
                } else {
                    beforeRegistrations.add(registration);
                }
                appended++;
            }
            if (asyncResultPatterns.isEmpty()) {
                continue;
            }
            if (asyncResultBefore && asyncResultAfter) {
                log.warn("Filter '{}' declares both isMatchAfter=false and true across dispatcher types; "
                        + "async result chain entry is placed before the existing chain", dynamic.getName());
            }
            // 框架异步结果链专用视图：一条链项覆盖所有声明路径，只执行一次。
            FilterWrapper asyncView = new FilterWrapper(dynamic.getFilter(), dynamic.getName(),
                    dynamic.getInitParameters());
            // 非空派发类型让异步结果链开关为 true；ASYNC 仅作占位，Servlet ASYNC 派发由上面的类型视图负责。
            asyncView.setDispatcherTypes(EnumSet.of(DispatcherType.ASYNC));
            asyncView.setServletAsyncDispatchEnabled(false);
            asyncView.setAsyncResultDispatchEnabled(true);
            WebFilterRegistration asyncRegistration = wrapFilterToRegistration(asyncView);
            asyncRegistration.addPathPatterns(asyncResultPatterns.toArray(new String[0]));
            if (asyncResultBefore) {
                beforeRegistrations.add(asyncRegistration);
            } else {
                afterRegistrations.add(asyncRegistration);
            }
            appended++;
        }
        // isMatchAfter=false 按规范插到既有链之前；整组 addAll(0, ...) 保持组内注册顺序
        registrations.addAll(0, beforeRegistrations);
        registrations.addAll(afterRegistrations);
        if (appended > 0) {
            initAllFilters();
            log.info("Registered {} dynamic filter chain entry/entries ({} before, {} after)", appended,
                    beforeRegistrations.size(), afterRegistrations.size());
        }
    }

    /**
     * 应用注解声明的派发类型。
     * <p>
     * {@code @WebFilter} 的 {@code dispatcherTypes} 默认值是 {@code {REQUEST}}，与 {@link FilterWrapper} 的默认一致，因此
     * 只在显式声明了类型时才改写 wrapper——否则等于把「注解默认值」和「适配器默认值」两套语义绑在一起，将来改任一侧都会静默改行为。
     * </p>
     * <p>
     * {@code ERROR} 没有对应派发链路（框架无 ERROR 派发），按编程式注册的做法跳过并告警，而不是整条配置在启动期失败：注解型配置无法像 {@code addFilter} 那样在调用点抛出并指出是哪个
     * filter。
     * </p>
     */
    private static void applyAnnotatedDispatcherTypes(jakarta.servlet.Filter filter, FilterWrapper wrapper) {
        jakarta.servlet.annotation.WebFilter webFilter = findWebFilter(filter);
        if (webFilter == null) {
            return;
        }
        jakarta.servlet.DispatcherType[] declared = webFilter.dispatcherTypes();
        if (declared.length == 0) {
            return;
        }
        Set<DispatcherType> types = new LinkedHashSet<>();
        boolean droppedError = false;
        for (jakarta.servlet.DispatcherType type : declared) {
            if (type == jakarta.servlet.DispatcherType.ERROR) {
                droppedError = true;
                continue;
            }
            types.add(toCoreType(type));
        }
        if (droppedError) {
            log.warn("Filter {} declares DispatcherType.ERROR in @WebFilter, which this framework never dispatches; "
                    + "the type is dropped", filter.getClass().getName());
        }
        // 显式声明（含「只剩 ERROR」）一律写入 wrapper：空集合表示四个开关全 false，任何派发（含异步链）都不执行；
        // 不能退回默认 REQUEST，否则「ERROR 专用」filter 会静默升格为全局 filter。
        wrapper.setDispatcherTypes(types);
    }

    /**
     * {@code jakarta.servlet.DispatcherType} → 框架 {@code DispatcherType}：core 模块不依赖 jakarta，两套枚举靠常量名一一对应。
     * <p>
     * 用 {@code valueOf(name())} 而不是 switch 是为了让两侧新增常量时立刻在运行期显形（switch 漏写只会静默走 default）， 映射表完整性由
     * {@code SupportWebFilterRegistryTest#toCoreType_coversEveryJakartaConstant} 兜住。
     * </p>
     */
    static DispatcherType toCoreType(jakarta.servlet.DispatcherType type) {
        return DispatcherType.valueOf(type.name());
    }

    /**
     * 解析 {@link jakarta.servlet.annotation.WebFilter} 的 {@code urlPatterns}/{@code value}， 使其路径限制对框架 {@link WebFilter}
     * 生效（框架 WebFilter 默认全路径生效）。
     * <p>
     * 使用 {@link AnnotatedElementUtils#findMergedAnnotation} 读取注解：被 AOP/CGLIB 代理或经 子类继承（非 {@code @Inherited}）的
     * Filter，{@code getClass().getAnnotation} 取不到注解会被 静默升格为全局 Filter；findMergedAnnotation 会沿超类/接口查找，与同模块
     * {@code FilterWrapper} 解析 initParams 的策略保持一致。
     * </p>
     */
    static String[] resolveUrlPatterns(jakarta.servlet.Filter filter) {
        jakarta.servlet.annotation.WebFilter webFilter = findWebFilter(filter);
        if (webFilter == null) {
            return new String[0];
        }
        String[] urlPatterns = webFilter.urlPatterns();
        if (urlPatterns.length == 0) {
            urlPatterns = webFilter.value();
        }
        return urlPatterns;
    }

    /**
     * 读取 {@link jakarta.servlet.annotation.WebFilter}（沿超类/接口合并查找），供 url-pattern 与 dispatcherTypes 共用一次解析。
     */
    private static jakarta.servlet.annotation.WebFilter findWebFilter(jakarta.servlet.Filter filter) {
        return AnnotatedElementUtils.findMergedAnnotation(filter.getClass(),
                jakarta.servlet.annotation.WebFilter.class);
    }
}
