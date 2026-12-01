package io.springperf.webtest;

import javax.servlet.http.HttpServletRequest;
import javax.validation.Valid;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/view")
public class ViewController {

    @ModelAttribute("localKey")
    public String localAttribute() {
        return "localValue";
    }

    @GetMapping("/hello")
    public String hello(@RequestParam(value = "name", defaultValue = "World") String name, Model model) {
        model.addAttribute("name", name);
        model.addAttribute("message", "Hello " + name + "!");
        return "hello";
    }

    @GetMapping("/redirect")
    public String redirect() {
        return "redirect:hello?name=redirected";
    }

    @GetMapping("/redirect-template/{id}")
    public String redirectTemplate(@PathVariable String id, Model model) {
        model.addAttribute("q", "kept");
        return "redirect:hello/{id}";
    }

    @GetMapping("/forward")
    public String forward(Model model) {
        model.addAttribute("name", "Forwarded");
        return "forward:/view/forward-target";
    }

    @GetMapping("/forward-target")
    public String forwardTarget(HttpServletRequest request, Model model) {
        // 目标应能以 Servlet request attribute 读到 forward 前的 model（对齐 Spring MVC）
        model.addAttribute("message", "request-attr=" + request.getAttribute("name"));
        return "hello";
    }

    @GetMapping("/flash-set")
    public String flashSet(RedirectAttributes redirectAttributes) {
        redirectAttributes.addAttribute("ordinary", "in-query");
        redirectAttributes.addFlashAttribute("flashMessage", "survived-redirect");
        return "redirect:/view/flash-show";
    }

    @PostMapping("/flash-post")
    public String flashPost(RedirectAttributes redirectAttributes) {
        redirectAttributes.addAttribute("ordinary", "from-post");
        redirectAttributes.addFlashAttribute("flashMessage", "posted-redirect");
        return "redirect:/view/flash-show";
    }

    @GetMapping("/flash-mav")
    public ModelAndView flashMav(RedirectAttributes redirectAttributes) {
        redirectAttributes.addAttribute("ordinary", "from-mav");
        redirectAttributes.addFlashAttribute("flashMessage", "mav-redirect");
        return new ModelAndView("redirect:/view/flash-show");
    }

    @GetMapping("/flash-async")
    public DeferredResult<String> flashAsync(RedirectAttributes redirectAttributes) {
        redirectAttributes.addAttribute("ordinary", "from-async");
        redirectAttributes.addFlashAttribute("flashMessage", "async-redirect");
        DeferredResult<String> result = new DeferredResult<>(5000L);
        new Thread(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException ignored) {
            }
            result.setResult("redirect:/view/flash-show");
        }).start();
        return result;
    }

    @GetMapping("/flash-show")
    public String flashShow(@RequestParam(value = "ordinary", required = false) String ordinary, Model model) {
        model.addAttribute("ordinary", ordinary);
        return "flash-show";
    }

    @GetMapping("/spring-view-bridge")
    public String springViewBridge() {
        return "spring-view-e2e";
    }

    @GetMapping("/negotiated")
    public String negotiated() {
        return "negotiated";
    }

    @GetMapping("/mav")
    public ModelAndView modelAndView(@RequestParam(value = "name", defaultValue = "MAV") String name) {
        return new ModelAndView("hello")
                .addObject("name", name)
                .addObject("message", "Hello from ModelAndView " + name + "!");
    }

    @GetMapping("/model-attr")
    public String modelAttribute(@ModelAttribute("form") UserForm form, Model model) {
        model.addAttribute("message", "bound " + form.getName() + "/" + form.getAge());
        return "hello";
    }

    @GetMapping("/advice")
    public String advice(Model model) {
        model.addAttribute("name", "advice");
        model.addAttribute("message", "app=" + model.getAttribute("appName")
                + ", title=" + model.getAttribute("globalTitle"));
        return "hello";
    }

    @GetMapping("/hello-beetl")
    public String helloBeetl(@RequestParam(value = "name", defaultValue = "Beetl") String name, Model model) {
        model.addAttribute("name", name);
        model.addAttribute("message", "Hello from Beetl " + name + "!");
        return "hello-beetl";
    }

    @GetMapping("/hello-ftl")
    public String helloFtl(@RequestParam(value = "name", defaultValue = "Ftl") String name, Model model) {
        model.addAttribute("name", name);
        model.addAttribute("message", "Hello from FreeMarker " + name + "!");
        return "hello-ftl";
    }

    @GetMapping("/hello-path/{name}")
    public String helloPath(Model model) {
        model.addAttribute("message", "path variable injected");
        return "hello-path";
    }

    @GetMapping("/binding")
    public String binding(@ModelAttribute("validForm") @Valid ValidatedForm form,
                          BindingResult bindingResult, Model model) {
        model.addAttribute("hasErrors", bindingResult.hasErrors());
        return "binding";
    }

    @GetMapping("/local")
    public String local(Model model) {
        model.addAttribute("name", "local");
        model.addAttribute("message", "localKey=" + model.getAttribute("localKey"));
        return "hello";
    }

    @GetMapping("/render-boom")
    public String renderBoom() {
        return "render-boom";
    }

    @GetMapping("/boom")
    public String boom() {
        throw new IllegalStateException("boom");
    }

    @ExceptionHandler(IllegalStateException.class)
    public String handleBoom(IllegalStateException ex, Model model) {
        model.addAttribute("name", "error");
        model.addAttribute("message", "handled: " + ex.getMessage());
        return "hello";
    }
}