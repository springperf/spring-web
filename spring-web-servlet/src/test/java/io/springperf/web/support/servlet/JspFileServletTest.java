package io.springperf.web.support.servlet;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JspFileServletTest {

    @Test
    void service_forwardsToFixedJspFile() throws Exception {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse resp = mock(HttpServletResponse.class);
        RequestDispatcher dispatcher = mock(RequestDispatcher.class);
        when(req.getRequestDispatcher("/jsp/hello.jsp")).thenReturn(dispatcher);
        Set<String> visited = new LinkedHashSet<>();
        when(req.getAttribute(JspFileServlet.VISITED_ATTRIBUTE)).thenReturn(visited);

        JspFileServlet servlet = new JspFileServlet("/jsp/hello.jsp");
        assertEquals("/jsp/hello.jsp", servlet.getJspFile());
        servlet.service(req, resp);

        verify(dispatcher).forward(req, resp);
        assertTrue(visited.isEmpty(), "正常 forward 结束后必须清理访问痕迹，避免后续 include 误判");
    }

    @Test
    void service_nestedForward_sharesVisitedSetAndLeavesNoMarker() throws Exception {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse resp = mock(HttpServletResponse.class);
        AtomicReference<Set<String>> stored = new AtomicReference<>(new LinkedHashSet<>());
        when(req.getAttribute(JspFileServlet.VISITED_ATTRIBUTE)).thenAnswer(inv -> stored.get());
        doAnswer(inv -> {
            stored.set(inv.getArgument(1));
            return null;
        }).when(req).setAttribute(eq(JspFileServlet.VISITED_ATTRIBUTE), any());

        JspFileServlet a = new JspFileServlet("/a.jsp");
        JspFileServlet b = new JspFileServlet("/b.jsp");
        RequestDispatcher aDispatcher = mock(RequestDispatcher.class);
        when(req.getRequestDispatcher("/a.jsp")).thenReturn(aDispatcher);
        // A 的 forward 里再同步派发 B，模拟两个注册项串成一条链
        doAnswer(inv -> {
            b.service(req, resp);
            return null;
        }).when(aDispatcher).forward(req, resp);
        when(req.getRequestDispatcher("/b.jsp")).thenReturn(mock(RequestDispatcher.class));

        a.service(req, resp);
        assertTrue(stored.get().isEmpty(), "嵌套 forward 全部结束后 request 属性不能残留访问标记: " + stored.get());

        // 同一请求再次派发 /a.jsp 不应被上一次的正常链误判为环
        a.service(req, resp);
        verify(aDispatcher, times(2)).forward(req, resp);
    }

    @Test
    void service_missingDispatcher_failsLoudly() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse resp = mock(HttpServletResponse.class);
        when(req.getRequestDispatcher("/jsp/missing.jsp")).thenReturn(null);

        JspFileServlet servlet = new JspFileServlet("/jsp/missing.jsp");
        assertThrows(ServletException.class, () -> servlet.service(req, resp));
    }

    @Test
    void service_dispatchedToOwnJspPath_failsInsteadOfRecursing() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse resp = mock(HttpServletResponse.class);
        // 某个映射把本 servlet 也覆盖到 /jsp/loop.jsp：forward 会再次命中自己
        when(req.getServletPath()).thenReturn("/jsp/loop.jsp");

        JspFileServlet servlet = new JspFileServlet("/jsp/loop.jsp");
        ServletException ex = assertThrows(ServletException.class, () -> servlet.service(req, resp));
        assertTrue(ex.getMessage().contains("/jsp/loop.jsp"), "错误信息应包含具体 JSP 路径: " + ex.getMessage());
        verify(req, never()).getRequestDispatcher(anyString());
    }

    @Test
    void service_mutualJspFileCycle_failsInsteadOfStackOverflow() {
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse resp = mock(HttpServletResponse.class);
        // 模拟 A(/b.jsp 映射到 /a.jsp) → B(/a.jsp 映射到 /b.jsp) → A 的第二次进入
        Set<String> visited = new LinkedHashSet<>();
        visited.add("/b.jsp");
        visited.add("/a.jsp");
        when(req.getAttribute(JspFileServlet.VISITED_ATTRIBUTE)).thenReturn(visited);
        when(req.getServletPath()).thenReturn("/a.jsp");

        JspFileServlet servlet = new JspFileServlet("/b.jsp");
        ServletException ex = assertThrows(ServletException.class, () -> servlet.service(req, resp));
        assertTrue(ex.getMessage().contains("/b.jsp"), "错误信息应包含形成环的 JSP 路径: " + ex.getMessage());
        verify(req, never()).getRequestDispatcher(anyString());
    }
}
