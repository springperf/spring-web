package io.springperf.webtest.flash;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * PRG（Post/Redirect/Get）+ flash 的 E2E 载体。
 * <p>
 * 重定向目标刻意把 {@code ?x=1} 放在 fragment 内：fragment 不会发给服务器，所以 {@code x=1} 绝不能成为目标请求参数， 否则后续 GET 永远匹配不上，flash 会滞留在 session
 * 里直到过期。
 * </p>
 * <p>
 * 用 {@code @Controller} 而不是 {@code @RestController}：{@code redirect:} 前缀要靠视图名解析成 RedirectView， {@code @RestController}
 * 会把返回串直接写进响应体。目标页用 {@code @ResponseBody} 单独声明为纯文本。
 * </p>
 */
@Controller
public class FlashRedirectController {

    /** POST 提交后带 flash 重定向；fragment 内的 '?' 是本用例的核心输入。 */
    @PostMapping("/e2e-flash/source")
    public String source(RedirectAttributes redirectAttributes) {
        redirectAttributes.addFlashAttribute("msg", "hello-flash");
        return "redirect:/e2e-flash/target#sec?x=1";
    }

    /** 目标页：把恢复出来的 flash 属性原样回显，没恢复出来则为空串。 */
    @GetMapping("/e2e-flash/target")
    @ResponseBody
    public String target(Model model) {
        Object msg = model.getAttribute("msg");
        return msg == null ? "" : msg.toString();
    }
}
