package org.springframework.web.servlet.config.annotation;

import org.springframework.http.MediaType;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Spring MVC {@code ContentNegotiationConfigurer} 的镜像实现。
 * <p>
 * 当前桥接 Accept 头驱动的视图选择：{@code mediaType(extension, mediaType)} 注册扩展名与媒体类型的映射， 桥接器把它转成「媒体类型 → 视图名后缀」。URL
 * 参数驱动（{@code favorParameter}）不在本框架支持范围内， 配置后启动期会给出 WARN。
 * </p>
 */
public class ContentNegotiationConfigurer {

    private final Map<String, MediaType> mediaTypes = new LinkedHashMap<>();
    private boolean ignoreAcceptHeader;
    private boolean favorParameter;

    public ContentNegotiationConfigurer mediaType(String extension, MediaType mediaType) {
        if (extension != null && mediaType != null) {
            mediaTypes.put(extension, mediaType);
        }
        return this;
    }

    public ContentNegotiationConfigurer mediaTypes(Map<String, MediaType> types) {
        if (types != null) {
            mediaTypes.putAll(types);
        }
        return this;
    }

    public ContentNegotiationConfigurer ignoreAcceptHeader(boolean ignore) {
        this.ignoreAcceptHeader = ignore;
        return this;
    }

    public ContentNegotiationConfigurer favorParameter(boolean favor) {
        this.favorParameter = favor;
        return this;
    }

    public ContentNegotiationConfigurer parameterName(String parameterName) {
        return this;
    }

    public Map<String, MediaType> getMediaTypes() {
        return Collections.unmodifiableMap(mediaTypes);
    }

    public boolean isIgnoreAcceptHeader() {
        return ignoreAcceptHeader;
    }

    public boolean isFavorParameter() {
        return favorParameter;
    }
}
