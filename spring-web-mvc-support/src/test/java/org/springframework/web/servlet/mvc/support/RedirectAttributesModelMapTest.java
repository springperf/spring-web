package org.springframework.web.servlet.mvc.support;

import org.junit.jupiter.api.Test;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.ui.ModelMap;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RedirectAttributesModelMapTest {

    @Test
    void ordinaryAttribute_goesToBothSelfAndDelegate() {
        ModelMap delegate = new ExtendedModelMap();
        RedirectAttributesModelMap attrs = new RedirectAttributesModelMap(delegate);

        attrs.addAttribute("q", "kept");

        assertEquals("kept", attrs.get("q"));
        assertEquals("kept", delegate.get("q"), "普通属性必须进入共享 Model 才能拼入 redirect query");
    }

    @Test
    void flashAttribute_staysOutOfDelegate() {
        ModelMap delegate = new ExtendedModelMap();
        RedirectAttributesModelMap attrs = new RedirectAttributesModelMap(delegate);

        attrs.addFlashAttribute("msg", "flash");

        assertFalse(attrs.containsKey("msg"), "flash 不应写入自身普通属性表");
        assertNull(delegate.get("msg"), "flash 不得进入共享 Model，否则会拼入 query");
        assertEquals("flash", attrs.getFlashAttributes().get("msg"));
    }

    @Test
    void addFlashAttribute_objectUsesConventionName() {
        ModelMap delegate = new ExtendedModelMap();
        RedirectAttributesModelMap attrs = new RedirectAttributesModelMap(delegate);

        attrs.addFlashAttribute("flash");

        assertEquals("flash", attrs.getFlashAttributes().get("string"));
    }

    @Test
    void getFlashAttributes_returnsLiveMap() {
        ModelMap delegate = new ExtendedModelMap();
        RedirectAttributesModelMap attrs = new RedirectAttributesModelMap(delegate);

        // 与 Spring MVC 一致：返回活 table，调用方写入立即可见（Spring 返回的也是同一个实例）
        attrs.getFlashAttributes().put("x", "y");

        assertEquals("y", attrs.getFlashAttributes().get("x"));
    }

    @Test
    void addAllAttributesAndMerge_delegateToSharedModel() {
        ModelMap delegate = new ExtendedModelMap();
        RedirectAttributesModelMap attrs = new RedirectAttributesModelMap(delegate);

        java.util.Map<String, Object> all = new java.util.LinkedHashMap<>();
        all.put("a", 1);
        all.put("b", 2);
        attrs.addAllAttributes(all);
        attrs.mergeAttributes(java.util.Collections.<String, Object>singletonMap("c", 3));

        assertEquals(1, delegate.get("a"));
        assertEquals(2, delegate.get("b"));
        assertEquals(3, delegate.get("c"));
    }
}
