package org.springframework.web.servlet.mvc.support;

import org.springframework.core.Conventions;
import org.springframework.ui.Model;
import org.springframework.ui.ModelMap;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Spring MVC {@code RedirectAttributesModelMap} 的镜像实现。
 * <p>
 * 普通属性同时写入自身与委托的共享 {@link ModelMap}（因此会按 redirect 规则拼入 query）； flash 属性只放在自身的独立 map 中，由框架的 FlashMapManager 在 redirect
 * 时存入 session、下次请求恢复一次后清除，不进入 query。
 * </p>
 */
public class RedirectAttributesModelMap extends ModelMap implements RedirectAttributes {

    private final ModelMap delegate;
    private final Map<String, Object> flashAttributes = new LinkedHashMap<>();

    public RedirectAttributesModelMap(ModelMap delegate) {
        this.delegate = delegate;
    }

    /** 对齐 Spring MVC 的 {@code RedirectAttributesModelMap(Model)} 构造器；ModelMap 视图直接透传。 */
    public RedirectAttributesModelMap(Model delegate) {
        this.delegate = delegate instanceof ModelMap ? (ModelMap) delegate : new ModelMap(delegate.asMap());
    }

    @Override
    public RedirectAttributesModelMap addAttribute(String attributeName, Object attributeValue) {
        super.addAttribute(attributeName, attributeValue);
        if (delegate != null) {
            delegate.addAttribute(attributeName, attributeValue);
        }
        return this;
    }

    @Override
    public RedirectAttributesModelMap addAttribute(Object attributeValue) {
        super.addAttribute(attributeValue);
        if (delegate != null) {
            delegate.addAttribute(attributeValue);
        }
        return this;
    }

    @Override
    public RedirectAttributesModelMap addAllAttributes(Collection<?> attributeCandidates) {
        super.addAllAttributes(attributeCandidates);
        if (delegate != null) {
            delegate.addAllAttributes(attributeCandidates);
        }
        return this;
    }

    @Override
    public RedirectAttributesModelMap addAllAttributes(Map<String, ?> attributes) {
        super.addAllAttributes(attributes);
        if (delegate != null) {
            delegate.addAllAttributes(attributes);
        }
        return this;
    }

    @Override
    public RedirectAttributesModelMap mergeAttributes(Map<String, ?> attributes) {
        super.mergeAttributes(attributes);
        if (delegate != null) {
            delegate.mergeAttributes(attributes);
        }
        return this;
    }

    @Override
    public RedirectAttributesModelMap addFlashAttribute(String attributeName, Object attributeValue) {
        flashAttributes.put(attributeName, attributeValue);
        return this;
    }

    @Override
    public RedirectAttributesModelMap addFlashAttribute(Object attributeValue) {
        return addFlashAttribute(Conventions.getVariableName(attributeValue), attributeValue);
    }

    /** 与 Spring MVC 一致：返回活的 flash 属性表，调用方的写入立即生效。 */
    @Override
    public Map<String, Object> getFlashAttributes() {
        return this.flashAttributes;
    }

    @Override
    public Map<String, Object> asMap() {
        return this;
    }
}
