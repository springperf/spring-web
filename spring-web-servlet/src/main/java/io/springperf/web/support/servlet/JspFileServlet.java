package io.springperf.web.support.servlet;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * {@code ServletContext.addJspFile} 登记的 servlet：把请求转发到固定的 JSP 文件。
 * <p>
 * 转发到 JSP 路径后由 {@code JspViewResolver} 的 {@code /**&#47;*.jsp} 路由命中 Jasper 渲染，而不是在这里直接持有第二个 Jasper 实例——这样
 * {@code JspFactory} / {@code InstanceManager} / {@code TldCache} 的初始化仍走框架唯一一处，避免重复 init 与配置漂移。
 * </p>
 */
public class JspFileServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    /** 请求级属性：本次请求已经进入过的 jspFile，用于阻断多个 addJspFile 注册项互相 forward 的环。 */
    static final String VISITED_ATTRIBUTE = JspFileServlet.class.getName() + ".visitedJspFiles";

    private final String jspFile;

    public JspFileServlet(String jspFile) {
        this.jspFile = jspFile;
    }

    /** 该注册项实际渲染的 JSP 路径。 */
    public String getJspFile() {
        return jspFile;
    }

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        // 若某个 URL 映射把这个 servlet 覆盖到了 jspFile 自身的路径上，forward 会再次命中自己并无限递归
        // （第二次进入时 servletPath 已等于 jspFile）。此时 fail-fast 给出可诊断的错误，而不是 StackOverflowError。
        if (jspFile.equals(req.getServletPath())) {
            throw new ServletException("JspFileServlet for '" + jspFile + "' was dispatched to its own JSP path: "
                    + "a URL mapping of this servlet covers the JSP file itself, which would forward to itself");
        }
        // 自路径比较抓不到两个注册项互相指向对方的 JSP（A.jsp→B.jsp→A.jsp）：servletPath 每次都在变。
        // 用请求级访问集合按 jspFile 判环；forward 保留 request attribute，所以整条派发链共享同一集合。
        @SuppressWarnings("unchecked")
        Set<String> existing = (Set<String>) req.getAttribute(VISITED_ATTRIBUTE);
        // 必须沿用同一个集合：嵌套 forward 的每一层都从 request 属性拿到它，并在自己的 finally 中移除自己。
        // 若这里复制一份，内层移除的是副本，request 属性会残留外层的 jspFile，后续同路径派发被误判成环。
        Set<String> visited = existing == null ? new LinkedHashSet<>() : existing;
        req.setAttribute(VISITED_ATTRIBUTE, visited);
        if (!visited.add(jspFile)) {
            throw new ServletException(
                    "JspFileServlet forward cycle detected at '" + jspFile + "' (visited: " + visited + ")");
        }
        try {
            RequestDispatcher dispatcher = req.getRequestDispatcher(jspFile);
            if (dispatcher == null) {
                throw new ServletException("No RequestDispatcher for JSP file: " + jspFile);
            }
            dispatcher.forward(req, resp);
        } finally {
            visited.remove(jspFile);
        }
    }
}
