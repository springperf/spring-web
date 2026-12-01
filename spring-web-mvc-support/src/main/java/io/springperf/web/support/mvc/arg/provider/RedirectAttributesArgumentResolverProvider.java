package io.springperf.web.support.mvc.arg.provider;

import io.springperf.web.context.WebContext;
import io.springperf.web.core.arg.StaticArgumentResolver;
import io.springperf.web.core.arg.provider.StaticArgumentResolverProvider;
import io.springperf.web.core.mapping.MappingHandlerMethod;
import io.springperf.web.support.mvc.flash.FlashMapSupport;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * 解析 {@link RedirectAttributes} 方法参数：返回绑定到共享 Model 的 {@code RedirectAttributesModelMap}， flash 属性留待
 * {@link FlashMapSupport#saveOutputFlashMap} 在 redirect 时存入 session。
 * <p>
 * order 必须早于框架的 {@code ModelArgumentResolverProvider}（{@code HIGHEST_PRECEDENCE + 100}）， 因为 RedirectAttributes 继承
 * Model，否则会被通用 Model provider 先认领成普通 Model。
 * </p>
 */
public class RedirectAttributesArgumentResolverProvider implements StaticArgumentResolverProvider {

    @Override
    public boolean supports(MethodParameter parameter, MappingHandlerMethod mappingContext) {
        return RedirectAttributes.class.isAssignableFrom(parameter.getParameterType());
    }

    @Override
    public StaticArgumentResolver getResolver(MethodParameter parameter, MappingHandlerMethod mappingContext,
            WebContext webContext) {
        return (request, response) -> FlashMapSupport.getOrCreate(request);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 50;
    }
}
