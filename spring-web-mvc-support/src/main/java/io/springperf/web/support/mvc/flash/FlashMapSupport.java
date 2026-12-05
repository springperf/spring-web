package io.springperf.web.support.mvc.flash;

import io.springperf.web.core.model.ModelContext;
import io.springperf.web.http.RequestAttribute;
import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.support.servlet.ServletAttribute;
import io.springperf.web.util.WebUtils;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import org.springframework.http.HttpHeaders;
import org.springframework.ui.ModelMap;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.servlet.FlashMap;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Spring MVC {@code RedirectAttributes} / {@code FlashMap} 的框架桥接：flash 属性在 redirect 时写入 session， 下一次请求恢复一次后清除，且不拼入
 * redirect 的 query。
 * <p>
 * 普通属性由 {@link RedirectAttributesModelMap} 同时写入共享 Model（因此正常拼 query）； flash 属性只留在解析出的实例里，由 {@link #saveOutputFlashMap}
 * 在 redirect 响应写出前存 session，{@link #retrieveInputFlashMap} 在下次请求 handler 前注入 Model。
 * </p>
 */
public final class FlashMapSupport {

    /**
     * session 中存放待消费 flash 列表的 key。
     * <p>
     * 取 Spring MVC {@code SessionFlashMapManager} 的属性名（{@code SessionFlashMapManager.class.getName() + ".FLASH_MAPS"}），
     * 便于与同一应用内的 Spring MVC 互认会话；本模块不依赖 spring-webmvc 编译期，因此写字面量。
     * </p>
     */
    public static final String SESSION_FLASH_MAP_KEY = "org.springframework.web.servlet.support.SessionFlashMapManager.FLASH_MAPS";

    /** 单次请求内解析出的 RedirectAttributes 实例，供 postHandle 取出 flash 属性。 */
    static final RequestAttribute<RedirectAttributesModelMap> OUTPUT_FLASH_KEY = RequestAttribute
            .createAttribute(RedirectAttributesModelMap.class);

    /** 本次请求恢复出来的 input flash，供 RequestContextUtils.getInputFlashMap 读取。 */
    private static final RequestAttribute<FlashMap> INPUT_FLASH_KEY = RequestAttribute.createAttribute(FlashMap.class);

    /** 默认 flash 存活时长：3 分钟（对齐 Spring MVC SessionFlashMapManager）。 */
    private static final long FLASH_TIMEOUT_MS = 3 * 60 * 1000L;

    /**
     * session 级串行锁的分段数。
     * <p>
     * 不能锁 {@link HttpSession} 实例本身：框架的 {@code PerfHttpSession} 是每请求新建的包装对象（共享状态在 session 数据里）， 锁包装对象等于不锁，并发请求会同时改同一个
     * ArrayList。这里按 session id 取固定桶，对任意存储实现都成立。
     * </p>
     */
    private static final int FLASH_LOCK_STRIPES = 64;

    private static final Object[] FLASH_LOCKS = new Object[FLASH_LOCK_STRIPES];

    static {
        for (int i = 0; i < FLASH_LOCK_STRIPES; i++) {
            FLASH_LOCKS[i] = new Object();
        }
    }

    private FlashMapSupport() {
    }

    /**
     * 同一 session 的 flash 列表读改写必须串行：底层是普通 ArrayList，并发 add/removeIf 会抛 {@code ConcurrentModificationException} 或静默丢数据。
     */
    private static Object flashLock(HttpSession session) {
        String sessionId = session.getId();
        if (sessionId == null || sessionId.isEmpty()) {
            return FLASH_LOCKS[0];
        }
        return FLASH_LOCKS[(sessionId.hashCode() & 0x7fffffff) % FLASH_LOCK_STRIPES];
    }

    /** 由参数解析器调用：创建绑定共享 Model 的 RedirectAttributes 并挂到本次请求。 */
    public static RedirectAttributesModelMap getOrCreate(WebServerHttpRequest req) {
        RedirectAttributesModelMap attrs = req.getRequestContext().getAttribute(OUTPUT_FLASH_KEY);
        if (attrs == null) {
            ModelMap model = ModelContext.getOrCreate(req);
            attrs = new RedirectAttributesModelMap(model);
            req.getRequestContext().setAttribute(OUTPUT_FLASH_KEY, attrs);
        }
        return attrs;
    }

    /** 本次请求恢复出的 input flash；未命中时为 null。 */
    public static FlashMap getInputFlashMap(WebServerHttpRequest req) {
        return req.getRequestContext().getAttribute(INPUT_FLASH_KEY);
    }

    /** 兼容显式调用 RequestContextUtils.saveOutputFlashMap 的场景，避免 postHandle 再存一次。 */
    public static void clearOutputFlashMap(WebServerHttpRequest req) {
        req.getRequestContext().setAttribute(OUTPUT_FLASH_KEY, null);
    }

    /**
     * 在 redirect 响应写出前把 flash 属性存入 session。非 redirect（无 Location 头或状态非 3xx）时不处理，避免把 flash 泄漏到无关请求。
     */
    public static void saveOutputFlashMap(WebServerHttpRequest req, WebServerHttpResponse resp) {
        if (!isRedirectStatus(resp)) {
            return;
        }
        saveOutputFlashMap(req, resp, resp.getHeaders().getFirst(HttpHeaders.LOCATION));
    }

    /**
     * 与 Spring {@code RequestContextUtils.saveOutputFlashMap} 对齐：调用方直接给出 Location 时， 以该参数为准，不再要求响应此时已是 3xx（原生 API
     * 的调用时点可能早于视图写状态码）。
     */
    public static void saveOutputFlashMap(WebServerHttpRequest req, WebServerHttpResponse resp, String location) {
        RedirectAttributesModelMap attrs = req.getRequestContext().getAttribute(OUTPUT_FLASH_KEY);
        if (attrs == null || attrs.getFlashAttributes().isEmpty() || location == null) {
            return;
        }

        FlashMap flash = new FlashMap();
        flash.putAll(attrs.getFlashAttributes());
        flash.setTargetPath(targetPath(location, req));
        flash.setTargetRequestParams(queryParams(location));
        flash.setExpirationTime(System.currentTimeMillis() + FLASH_TIMEOUT_MS);

        HttpServletRequest servletRequest = ServletAttribute.getAdapterContext(req, resp).getRequest();
        HttpSession session = servletRequest.getSession(true);
        // 与 Spring SessionFlashMapManager 一致：同一 session 的 save/retrieve 必须串行，
        // 否则并发请求可重复消费同一条 flash 或触发 ConcurrentModificationException。
        // 锁按 session id 取桶，不能锁 session 包装对象（见 FLASH_LOCK_STRIPES 说明）。
        synchronized (flashLock(session)) {
            @SuppressWarnings("unchecked")
            List<FlashMap> pending = (List<FlashMap>) session.getAttribute(SESSION_FLASH_MAP_KEY);
            if (pending == null) {
                pending = new ArrayList<>();
            }
            pending.removeIf(FlashMap::isExpired);
            pending.add(flash);
            // 列表是原地修改的，必须写回属性：会话落盘只看内容版本号，不写回则重启/重载后新增的 flash 丢失、
            // 已消费的 flash 也可能从旧快照复现。
            session.setAttribute(SESSION_FLASH_MAP_KEY, pending);
        }
    }

    /**
     * 在 handler 执行前从 session 恢复一条匹配的 flash 并注入 Model，随后从 session 删除（一次性消费）。 无 session / 无 flash / 目标路径不匹配时不做任何事。
     */
    public static void retrieveInputFlashMap(WebServerHttpRequest req, WebServerHttpResponse resp) {
        HttpServletRequest servletRequest = ServletAttribute.getAdapterContext(req, resp).getRequest();
        HttpSession session = servletRequest.getSession(false);
        if (session == null) {
            return;
        }

        String path = req.getPath();
        // null 表示「还没解析过请求参数」；解析可能要读请求体，所以只在确实有 flash 声明了
        // targetRequestParams 时才做，而且必须退到锁外做（见下面的 needParams 分支）。
        MultiValueMap<String, String> requestParams = null;
        FlashMap matched = null;
        while (true) {
            boolean needParams = false;
            synchronized (flashLock(session)) {
                @SuppressWarnings("unchecked")
                List<FlashMap> pending = (List<FlashMap>) session.getAttribute(SESSION_FLASH_MAP_KEY);
                if (pending == null || pending.isEmpty()) {
                    return;
                }
                boolean dirty = pending.removeIf(FlashMap::isExpired);

                List<FlashMap> matches = null;
                for (FlashMap candidate : pending) {
                    if (!isPathMatch(candidate, path)) {
                        continue;
                    }
                    MultiValueMap<String, String> expected = candidate.getTargetRequestParams();
                    if (!expected.isEmpty()) {
                        if (requestParams == null) {
                            // 参数表对 POST 可能要解析 body：不能把这次 IO 放进 session 分片锁里，
                            // 先退出锁解析，再回来重新匹配。
                            needParams = true;
                            break;
                        }
                        if (!isParamMatch(expected, requestParams)) {
                            continue;
                        }
                    }
                    if (matches == null) {
                        matches = new ArrayList<>(2);
                    }
                    matches.add(candidate);
                }

                if (!needParams && matches != null) {
                    if (matches.size() > 1) {
                        // 与 Spring AbstractFlashMapManager 一致：按 FlashMap.compareTo（带目标路径的优先、targetRequestParams 更多者优先）
                        // 稳定排序后取第一条；完全并列时保持写入顺序，先写入的先消费。
                        Collections.sort(matches);
                    }
                    matched = matches.get(0);
                    // 按身份命中，并按「目标路径 + targetRequestParams」删除所有等价项：重复提交产生的多条同目标 flash
                    // 只暴露一条，不能让剩余副本成为下一次请求的幽灵消息；目标参数不同的条目（通用 vs 带参）继续保留，
                    // 避免并发 PRG 流互相串台。不能用 remove(Object)：FlashMap 是 LinkedHashMap 子类，equals 只比内容。
                    for (Iterator<FlashMap> iterator = pending.iterator(); iterator.hasNext();) {
                        FlashMap current = iterator.next();
                        if (current == matched || sameTarget(matched, current)) {
                            iterator.remove();
                        }
                    }
                    matched.setRequestPath(path);
                    dirty = true;
                }
                if (dirty) {
                    if (pending.isEmpty()) {
                        session.removeAttribute(SESSION_FLASH_MAP_KEY);
                    } else {
                        session.setAttribute(SESSION_FLASH_MAP_KEY, pending);
                    }
                }
            }
            if (!needParams) {
                break;
            }
            requestParams = req.getParameterMap();
            if (requestParams == null) {
                requestParams = new LinkedMultiValueMap<>();
            }
        }

        if (matched == null) {
            return;
        }
        req.getRequestContext().setAttribute(INPUT_FLASH_KEY, matched);
        ModelMap model = ModelContext.getOrCreate(req);
        for (Map.Entry<String, Object> entry : matched.entrySet()) {
            model.addAttribute(entry.getKey(), entry.getValue());
        }
    }

    /** 与 Spring {@code AbstractFlashMapManager#isFlashMapForRequest} 一致：目标路径为空表示不限路径，带不带结尾 '/' 都算命中。 */
    private static boolean isPathMatch(FlashMap flash, String path) {
        String target = flash.getTargetPath();
        return target == null || target.isEmpty() || target.equals(path) || (target + "/").equals(path);
    }

    /**
     * flash 声明的 {@code targetRequestParams} 必须全部出现在本次请求参数中（同一 name 的多个值需全部命中）。
     */
    private static boolean isParamMatch(MultiValueMap<String, String> expected, MultiValueMap<String, String> actual) {
        for (Map.Entry<String, List<String>> entry : expected.entrySet()) {
            List<String> actualValues = actual.get(entry.getKey());
            if (actualValues == null || !actualValues.containsAll(entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 两条 flash 是否指向同一目标；用于只清理重复提交产生的等价副本，不误删不同参数的并发 PRG 条目。
     * <p>
     * 注意 fragment 对服务端不可见：只差 fragment 的两条 redirect（如 {@code /show#a} 与 {@code /show#b}）在这里是同一目标，
     * 先被消费的那条会把另一条一并清掉。这是刻意对齐 Spring 的行为——它们对应的本来就是同一个请求，留着只会成为幽灵消息。
     * </p>
     */
    private static boolean sameTarget(FlashMap left, FlashMap right) {
        return Objects.equals(left.getTargetPath(), right.getTargetPath())
                && left.getTargetRequestParams().equals(right.getTargetRequestParams());
    }

    /**
     * 抽出 Location 中的 query 作为目标请求参数，与 Spring {@code RequestContextUtils#saveOutputFlashMap} 一致。
     * <p>
     * 必须解码：请求侧 {@code getParameterMap()} 返回的是解码后的值，若保存编码串，{@code targetRequestParams} 永远匹配不上。 用 {@link URLDecoder} 而非纯
     * percent-decode，是为了与 Servlet 的 form 解码口径（{@code +} 视作空格）保持一致。
     * </p>
     */
    private static MultiValueMap<String, String> queryParams(String location) {
        MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
        // fragment 内的 '?' 不是 query 起点：WebUtils.queryPart 先按 '#' 截断，否则 /target#sec?x=1 会把
        // fragment 里的 x=1 误当成目标请求参数，导致 flash 与真实请求匹配不上而滞留到过期。
        String query = WebUtils.queryPart(location);
        if (query.isEmpty()) {
            return params;
        }
        // query 可能只有一个 '?'（Location 以 '?' 结尾）：substring(1) 得到空串，split 后由下面的 isEmpty 跳过。
        for (String pair : query.substring(1).split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            params.add(decodeQueryValue(name), decodeQueryValue(value));
        }
        return params;
    }

    private static String decodeQueryValue(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (IllegalArgumentException | UnsupportedEncodingException ignored) {
            // 畸形 Location（非法 % 序列）：保留原串，不让一次重定向因此失败
            return value;
        }
    }

    private static boolean isRedirectStatus(WebServerHttpResponse resp) {
        return resp.getStatus() != null && resp.getStatus().value() >= 300 && resp.getStatus().value() < 400;
    }

    /**
     * 从 Location 头抽取目标路径：支持绝对 URL，去掉 fragment、query、路径参数（如 jsessionid）与 context-path。
     */
    private static String targetPath(String location, WebServerHttpRequest req) {
        String path = location;
        int hash = path.indexOf('#');
        if (hash >= 0) {
            path = path.substring(0, hash);
        }
        int q = path.indexOf('?');
        if (q >= 0) {
            path = path.substring(0, q);
        }
        if (path.contains("://")) {
            try {
                String rawPath = URI.create(path).getRawPath();
                if (rawPath != null && !rawPath.isEmpty()) {
                    path = rawPath;
                }
            } catch (IllegalArgumentException ignored) {
                // 非标准 Location：保留原字符串继续按相对路径处理
            }
        }
        // Servlet 路径参数（;jsessionid=... 等）不属于目标路径
        for (int semicolon = path.indexOf(';'); semicolon >= 0; semicolon = path.indexOf(';')) {
            int slash = path.indexOf('/', semicolon);
            path = slash >= 0 ? path.substring(0, semicolon) + path.substring(slash) : path.substring(0, semicolon);
        }
        String contextPath = req.getWebContext() != null ? req.getWebContext().getContextPath() : null;
        if (contextPath != null && !contextPath.isEmpty()
                && (path.equals(contextPath) || path.startsWith(contextPath + "/"))) {
            path = path.substring(contextPath.length());
        }
        return path.isEmpty() ? "/" : path;
    }
}
