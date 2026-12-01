package io.springperf.web.core.filter;

/**
 * 框架内部的派发类型，供 Servlet 适配层把 {@code jakarta.servlet.DispatcherType} 映射到框架侧，并用于 FORWARD / INCLUDE / Servlet ASYNC
 * 内层过滤链的选择。
 * <p>
 * core 模块不依赖 jakarta.servlet-api，故不使用 {@code jakarta.servlet.DispatcherType}；两套枚举靠常量名一一对应。
 * </p>
 * <p>
 * {@link #ASYNC} 仅表示 {@code AsyncContext.dispatch(path)} 的重新映射派发，开关是 {@link WebFilter#runOnServletAsyncDispatch()}。
 * 框架的异步结果链（Callable / DeferredResult 完成后写回结果）不是派发类型，走独立的 {@code WebFilterRegistry#doAsyncFilter} 与
 * {@link WebFilter#runOnAsyncResultDispatch()}，不经本枚举。
 * </p>
 */
public enum DispatcherType {

    REQUEST, FORWARD, INCLUDE, ASYNC, ERROR;
}
