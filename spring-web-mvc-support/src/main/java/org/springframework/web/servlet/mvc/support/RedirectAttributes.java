package org.springframework.web.servlet.mvc.support;

import org.springframework.ui.Model;

import java.util.Map;

/**
 * Spring MVC {@code RedirectAttributes} 的镜像接口，供 controller 直接 import。
 * <p>
 * 语义对齐 Spring MVC：普通属性经 {@link Model#addAttribute(String, Object)} 进入共享 Model，redirect 时拼入 query； flash 属性经
 * {@link #addFlashAttribute(String, Object)} 存入独立的临时容器，只在下一次请求可见，不拼入 query。
 * </p>
 */
public interface RedirectAttributes extends Model {

    RedirectAttributes addFlashAttribute(String attributeName, Object attributeValue);

    RedirectAttributes addFlashAttribute(Object attributeValue);

    /** 本次请求注册的 flash 属性副本。 */
    Map<String, Object> getFlashAttributes();
}
