package org.springframework.web.servlet;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Spring MVC {@code FlashMap} 的镜像实现：flash 属性的请求间传递容器。
 * <p>
 * 仅保留 Spring MVC 常用 API（目标路径、目标请求参数、请求路径、过期时间、{@code putNow}），供 controller 与桥接层共用； 框架内部按「redirect 时存入
 * session、下次请求恢复一次后清除」的语义处理。
 * </p>
 */
public class FlashMap extends LinkedHashMap<String, Object> implements Comparable<FlashMap> {

    private static final long serialVersionUID = 1L;

    private String targetPath;
    private String requestPath;
    private long expirationTime;

    /** 期望命中的请求参数：只有全部出现时才把这条 flash 交给该请求（对齐 Spring MVC）。 */
    private final MultiValueMap<String, String> targetRequestParams = new LinkedMultiValueMap<>();

    public void setTargetPath(String targetPath) {
        this.targetPath = targetPath;
    }

    public String getTargetPath() {
        return this.targetPath;
    }

    public void addTargetRequestParam(String name, String value) {
        this.targetRequestParams.add(name, value);
    }

    public void addTargetRequestParams(MultiValueMap<String, String> params) {
        for (Map.Entry<String, List<String>> entry : params.entrySet()) {
            for (String value : entry.getValue()) {
                addTargetRequestParam(entry.getKey(), value);
            }
        }
    }

    public void setTargetRequestParams(MultiValueMap<String, String> params) {
        this.targetRequestParams.clear();
        addTargetRequestParams(params);
    }

    public MultiValueMap<String, String> getTargetRequestParams() {
        return this.targetRequestParams;
    }

    public String getRequestPath() {
        return this.requestPath;
    }

    public void setRequestPath(String requestPath) {
        this.requestPath = requestPath;
    }

    /**
     * 目标路径未设置时用当前请求路径填充（对齐 Spring MVC 的惰性目标路径语义）。
     */
    public String getOrUpdateTargetPath(HttpServletRequest request) {
        if (this.targetPath == null) {
            this.targetPath = request.getRequestURI();
        }
        return this.targetPath;
    }

    public void setExpirationTime(long expirationTime) {
        this.expirationTime = expirationTime;
    }

    public long getExpirationTime() {
        return this.expirationTime;
    }

    /**
     * 与 Spring MVC 同口径：未设置过期时间（默认 0）即视为已过期。
     * <p>
     * 这样漏设过期时间的条目会被 {@code removeIf(isExpired)} 回收，而不是永久留在 session 里。
     * </p>
     */
    public boolean isExpired() {
        return this.expirationTime < System.currentTimeMillis();
    }

    /**
     * 与 Spring MVC 一致：带目标路径的排在前面；路径条件相同时，{@code targetRequestParams} 更多的排在前面。
     * <p>
     * 多条 flash 同时命中一个请求时，用它选出「最具体」的一条消费。
     * </p>
     */
    @Override
    public int compareTo(FlashMap other) {
        int thisHasPath = this.targetPath != null ? 1 : 0;
        int otherHasPath = other.targetPath != null ? 1 : 0;
        if (thisHasPath != otherHasPath) {
            return otherHasPath - thisHasPath;
        }
        return other.targetRequestParams.size() - this.targetRequestParams.size();
    }

    /** 保证以直系 Map 条目参与渲染（覆写以保留 Spring MVC 的 API：key 类型为 String）。 */
    public void putNow(String key, Object value) {
        super.put(key, value);
    }
}
