# 14 · starter 自动配置

> [← 返回索引](00-README.md) | 上一篇：[13 · batch 模块](13-batch-module.md) | 下一篇：[15 · 性能优化全览](15-performance-optimizations.md)

---

## 引子：让框架像 Spring Boot 应用一样"开箱即用"

前 13 篇的组件——`WebContext`、`MappingRegistry`、`DispatcherHandler`、`NettyHttpServer`——它们如何被 Spring Boot 容器发现、装配、启动？

`spring-boot-starter-web` 模块的职责是**把框架的 40+ 个核心组件通过 Spring Boot 的自动配置机制（条件注解 + `AutoConfiguration.imports`）组装成一个开箱即用的 Web 服务器**。用户只需引入一个 starter 依赖，所有组件自动就位，配置通过 `application.properties` 覆盖。

**核心问题**：15 个自动配置类如何分工？条件装配链如何编排？Actuator、OpenAPI、SBA、Spring Data 等生态组件如何桥接？

---

## 一、自动配置体系总览

### 1.1 注册入口

`spring-boot-starter-web` 在 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 中注册了 15 个自动配置类（Spring Boot 3.x 标准格式，取代了旧版 `spring.factories`）：

```properties
io.springperf.web.autoconfigure.SpringWebAutoConfiguration
io.springperf.web.autoconfigure.SpringWebRuntimeHintsConfiguration
io.springperf.web.autoconfigure.WebServerInitializedEventAutoConfiguration
io.springperf.web.autoconfigure.SpringWebServletAutoConfiguration
io.springperf.web.autoconfigure.SpringWebMvcSupportAutoConfiguration
io.springperf.web.autoconfigure.ActuatorEndpointAutoConfiguration
io.springperf.web.autoconfigure.SpringDataWebCompatibilityAutoConfiguration
io.springperf.web.autoconfigure.SpringBootAdminClientAutoConfiguration
io.springperf.web.autoconfigure.OpenApiAutoConfiguration
io.springperf.web.autoconfigure.SwaggerUiAutoConfiguration
io.springperf.web.autoconfigure.SpringWebViewAutoConfiguration
io.springperf.web.autoconfigure.SpringWebBatchAutoConfiguration
io.springperf.web.autoconfigure.JspViewAutoConfiguration
io.springperf.web.autoconfigure.SpringWebViewExchangeAutoConfiguration
io.springperf.web.autoconfigure.SpringWebPropertyRefreshAutoConfiguration
```

全部 15 个类使用 `@AutoConfiguration`（隐含 `proxyBeanMethods=false`），不再依赖 `.imports` 文件的书写顺序：
以 `SpringWebAutoConfiguration` 为根，依赖 `WebContext` 的配置用 `@AutoConfigureAfter(SpringWebAutoConfiguration.class)` 显式声明顺序，
`SpringWebMvcSupportAutoConfiguration` 排在 Servlet 桥接之后，`SwaggerUiAutoConfiguration` 排在 `OpenApiAutoConfiguration` 之后；
SBA 桥接保留既有的 `@AutoConfigureBefore(name=...)`。`AutoConfigurationContractTest` 锁定条目集合、注解规范与排序引用的可达性，
`AutoConfigurationConditionTest` / `OpenApiSwitchConditionTest` 用 `ApplicationContextRunner` 做真实条件求值。

额外在 `spring.factories` 中注册了一个 `ApplicationContextFactory`：

```properties
org.springframework.boot.ApplicationContextFactory=\
io.springperf.web.autoconfigure.support.WebServerApplicationContextFactory
```

`WebServerApplicationContextFactory`（`@Order(-10000)`）用 `AotDetector.useGeneratedArtifacts()` 区分上下文类型：AOT/native 下返回 `GenericApplicationContext`（AOT 初始化器直接注册 bean 定义，无需运行时注解扫描），否则返回 `AnnotationConfigApplicationContext`。**对齐 Spring Boot 官方行为**——若一律返回注解驱动上下文，native 下 refresh 时反射实例化 `ConfigurationClassPostProcessor` 会因缺 hints 崩溃（`NoSuchMethodException`）。

### 1.2 配置类的职责分工

| # | 配置类 | 条件 | 职责 |
|---|--------|------|------|
| 1 | `SpringWebAutoConfiguration` | `DispatcherHandler` 在类路径 | 核心装配：WebContext、NettyHttpServer、Validator、AccessLog、Micrometer 指标、Spring MVC 冲突检测 |
| 2 | `WebServerInitializedEventAutoConfiguration` | `WebServerInitializedEvent` 在类路径 | Netty 启动后发射 `WebServerInitializedEvent` |
| 3 | `SpringWebServletAutoConfiguration` / `SpringWebMvcSupportAutoConfiguration` | Servlet：`ServletAdapterContext` 在类路径；MVC：`org.springframework.web.servlet.HandlerInterceptor` 在类路径 | Support 桥接层：DispatcherHandler、InterceptorRegistry、FilterWrapper、WebMvcConfigurerBridge、Session 管理 |
| 4 | `ActuatorEndpointAutoConfiguration` | `ExposableWebEndpoint` 在类路径 | Actuator 端点：扫描、注册、管理端口 |
| 5 | `SpringDataWebCompatibilityAutoConfiguration` | `ProjectingArgumentResolverRegistrar` 存在，`RequestMappingHandlerAdapter` 不存在 | Spring Data 兼容：移除冲突的 BPP |
| 6 | `SpringBootAdminClientAutoConfiguration` | SBA `ApplicationFactory` 在类路径 | SBA 客户端：框架感知的 `ApplicationFactory` |
| 7 | `OpenApiAutoConfiguration` | `OpenApiCustomizer` 在类路径 | OpenAPI 文档：路由暴露 |
| 8 | `SwaggerUiAutoConfiguration` | `OpenApiCustomizer` 在类路径 | Swagger UI：端点 + 静态资源 |
| 9 | `SpringWebViewAutoConfiguration` / `JspViewAutoConfiguration` / `SpringWebViewExchangeAutoConfiguration` | 相应视图引擎在类路径 | 视图渲染：Thymeleaf / FreeMarker / Beetl、JSP、ViewExchange |
| 10 | `SpringWebBatchAutoConfiguration` | `BatchMapping` 在类路径 | Batch 模块：`BatchRegistry` + Micrometer 指标 |
| 11 | `SpringWebPropertyRefreshAutoConfiguration` | `@ConditionalOnBean(WebContext.class)` + `@AutoConfigureAfter(SpringWebAutoConfiguration.class)` | 属性热刷新 |
| 12 | `SpringWebRuntimeHintsConfiguration` | 无条件（独立注册） | GraalVM 可达性提示；与事件自动配置解耦，避免被 `exclude` 连带丢失 |

---

## 二、核心自动配置：`SpringWebAutoConfiguration`

### 2.1 条件守卫

`SpringWebAutoConfiguration` 使用 `@ConditionalOnClass(DispatcherHandler.class)`作为入口条件。由于 `DispatcherHandler` 是 `spring-web`（核心模块）的类，只要框架在类路径上，条件就满足。

### 2.2 Bean 定义

配置类定义了 8 个 Bean（含 1 个内嵌配置类的 Bean 与 1 个 BFPP）：

| Bean | 方法 | 条件 | 说明 |
|------|------|------|------|
| `DispatcherHandler` | `dispatcherHandler()` | `@ConditionalOnMissingBean` | 中央分发器，可被用户自定义覆盖 |
| `ApplicationProperties` | `applicationProperties(Environment)` | `@ConditionalOnMissingBean` | 类型安全的配置属性 |
| `WebContext` | `webContext()` | `@ConditionalOnMissingBean` | 顶层组件容器，驱动全部生命周期 |
| `NettyHttpServer` | `nettyHttpServer()` | `@ConditionalOnMissingBean` | Netty 服务器，`SmartLifecycle` 启停 |
| `Validator` | `validator()` | `@ConditionalOnMissingBean` + `@ConditionalOnClass(name = "jakarta.validation.Validator")` | 可选 Bean Validation |
| `AccessLogWebFilter` | `accessLogWebFilter(Environment, ApplicationProperties)` | `@ConditionalOnProperty(name = "server.accesslog.enabled", havingValue = "true")` | 可选访问日志 |
| `WebMetrics` | `micrometerWebMetrics()`（内嵌 `MicrometerWebMetricsConfiguration`） | `@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")` + `@ConditionalOnBean(MeterRegistry.class)` | 请求耗时/异常/线程池指标 |
| `springMvcConflictGuard` | `springMvcConflictGuard()`（`static` `BeanFactoryPostProcessor`） | 无条件 | 在 bean 定义加载后、实例化前检测 `spring-boot-starter-web`(MVC) 冲突并抛 `IllegalStateException`——比在 `webContext()` 里检测更早暴露问题 |

### 2.3 `WebContext` 的初始化链

`WebContext` 的构造方法是整个框架的启动入口：

```java
// SpringWebAutoConfiguration.java
@Bean @ConditionalOnMissingBean
public WebContext webContext(List<DispatcherHandler> dispatcherHandlers, ApplicationProperties props) {
    return new WebContext(dispatcherHandlers.get(0), props);
}
```

`WebContext` 虽实现 `InitializingBean`，但 `afterPropertiesSet()` 是 no-op。真正的三阶段生命周期由 `NettyHttpServer.start()` 触发（`NettyHttpServer` 是 `SmartLifecycle`，`phase=Integer.MAX_VALUE` 最后启动），详见 [03 篇](03-component-lifecycle.md) 四节：

```
Spring 容器 refresh 完毕，所有 Bean 就绪
  ↓
LifecycleProcessor 按 phase 升序调 SmartLifecycle.start()
  ↓
NettyHttpServer.start()                    (phase=MAX_VALUE 最后启动)
  ├─ webContext.startLifecycle()
  │    ├── 1. initWithWebContext()     → 依赖装配，Registry 间引用注入
  │    ├── 2. initComponentPhase1()    → 扫描 Spring Bean，注册 Mapping
  │    ├── 3. initComponentPhase2()    → 构建内部数据结构，Batch 安装
  │    └── 4. initComponentPhase3()    → 预热，fail-fast 校验
  │
  └─ bootstrap.bind(port)              → Netty 端口绑定（在生命周期之后）
```

### 2.4 `NettyHttpServer` 的 SSL 支持

`nettyHttpServer()` 方法通过 `SslContextFactory.createServerSslContext` 读取 `server.ssl.*` 配置，有条件地创建 SSL 上下文：

```java
// SpringWebAutoConfiguration.java
public NettyHttpServer nettyHttpServer(WebContext webContext, Environment environment,
                                       ObjectProvider<PipelineCustomizer> pipelineCustomizerProvider) {
    boolean http2Enabled = environment.getProperty("server.http2.enabled", boolean.class, false);
    SslContext sslContext = SslContextFactory.createServerSslContext(environment, "server.ssl.", http2Enabled);
    NettyHttpServer server = new NettyHttpServer(webContext, sslContext, pipelineCustomizerProvider.getIfAvailable());
    webContext.registerWebComponent(server);
    return server;
}
```

`PipelineCustomizer` 通过 `ObjectProvider` 注入（可选），允许用户在 Netty pipeline 中插入自定义 handler。

### 2.5 Micrometer 指标集成

`MicrometerWebMetricsConfiguration`是 `SpringWebAutoConfiguration` 的内部配置类，在 `MeterRegistry` 在类路径时生效：

```java
// SpringWebAutoConfiguration.java
@Bean @ConditionalOnMissingBean
public WebMetrics micrometerWebMetrics(io.micrometer.core.instrument.MeterRegistry meterRegistry,
                                        NettyHttpServer nettyHttpServer) {
    // Netty 层 Gauge
    Gauge.builder("netty.connections.active",
            nettyHttpServer, NettyHttpServer::getActiveConnectionCount)
            .description("Active TCP connections")
            .register(meterRegistry);

    Gauge.builder("netty.eventloop.pending.tasks",
            nettyHttpServer, server -> { ... })
            .description("Pending tasks across all EventLoops")
            .register(meterRegistry);

    return new MicrometerWebMetrics(meterRegistry);
}
```

注册的指标：

| 指标名 | 类型 | 说明 |
|--------|------|------|
| `netty.connections.active` | Gauge | 当前活跃 TCP 连接数 |
| `netty.eventloop.pending.tasks` | Gauge | 所有 EventLoop 的待处理任务总数 |
| `dispatcher.request.duration` | Timer | 请求处理耗时，tag: `method`, `path`, `status` |
| `dispatcher.exception` | Counter | 异常计数，tag: `type`, `resolved` |
| `dispatcher.async.active.lifecycles` | Gauge | 在飞异步生命周期数（未归零 = 有异步分发未终结） |
| `pool.{name}.active.threads` | Gauge | 业务线程池活跃线程数 |
| `pool.{name}.queue.size` | Gauge | 业务线程池队列大小 |
| `pool.{name}.completed.tasks` | Gauge | 业务线程池已完成任务数 |

### 2.6 Spring MVC 冲突检测

`springMvcConflictGuard()`使用 `BeanFactoryPostProcessor` 在容器初始化早期检测 `spring-boot-starter-web`（Tomcat）与框架的冲突：

```java
// SpringWebAutoConfiguration.java
@Bean
public static BeanFactoryPostProcessor springMvcConflictGuard() {
    return beanFactory -> assertNoSpringMvcConflict();
}

private static void assertNoSpringMvcConflict() {
    try { Class.forName("org.springframework.web.servlet.DispatcherServlet"); }
    catch (ClassNotFoundException e) { return; }
    throw new IllegalStateException(
            "Detected spring-boot-starter-web on the classpath. ...");
}
```

`BeanFactoryPostProcessor` 在 bean 定义加载后、实例化前执行（`SpringWebAutoConfiguration.springMvcConflictGuard()`），比原 `webContext` bean 方法（实例化阶段）更早暴露问题。用户如果同时引入了 `spring-boot-starter-web`（Tomcat）和本框架的 starter，会在启动初期立即收到 `IllegalStateException`，避免两个 Web 服务器冲突。

---

## 三、Support 桥接自动配置：`SpringWebServletAutoConfiguration` / `SpringWebMvcSupportAutoConfiguration`

### 3.1 条件与入口

`SpringWebServletAutoConfiguration` 使用 `@ConditionalOnClass(name = "io.springperf.web.support.servlet.context.ServletAdapterContext")`，仅在 `spring-web-servlet` 在类路径时生效，实现了 `ApplicationContextAware`；`SpringWebMvcSupportAutoConfiguration` 使用 `@ConditionalOnClass(name = "org.springframework.web.servlet.HandlerInterceptor")`，仅在 `spring-web-mvc-support` 在类路径时生效。`SpringWebServletAutoConfiguration` 在初始化时持有 Spring `ApplicationContext` 引用，用于 `FilterWrapper` 中的 `DelegatingFilterProxy` 解析。

### 3.2 Bean 定义

两个配置类分别定义 Bean：`SpringWebServletAutoConfiguration` **14 个**，`SpringWebMvcSupportAutoConfiguration` **5 个**（注意归属——拦截器/Advice/emitter/bridge 四项在 MVC 配置类，不在 Servlet 配置类）：

| Bean | 所属配置类 | 说明 |
|------|-----------|------|
| `supportDispatcherHandler` | Servlet | 扩展 `DispatcherHandler`，增加 `RequestContextHolder` 初始化 |
| `httpServletRequestProvider` / `httpServletResponseProvider` | Servlet | 解析 `HttpServletRequest` / `HttpServletResponse` 参数 |
| `servletRequestProvider` / `servletResponseProvider` | Servlet | 解析 `ServletRequest` / `ServletResponse` 参数 |
| `webRequestArgumentResolverProvider` | Servlet | 解析 `WebRequest`/`NativeWebRequest` 参数 |
| `sessionAttributeArgumentResolverProvider` | Servlet | 解析 `@SessionAttribute` 参数 |
| `sessionAttributesInterceptor` | Servlet | `@SessionAttributes` 模型同步 |
| `sessionStatusArgumentResolverProvider` | Servlet | 解析 `SessionStatus` 参数 |
| `sessionScopeBeanFactoryPostProcessor` | Servlet（static BFPP） | session scope 支持 |
| `supportWebFilterRegistry` | Servlet | 自动注册 `jakarta.servlet.Filter` Bean 为 `WebFilter` |
| `perfServletContext` | Servlet | `ServletContext` 实现 |
| `supportServletRegistry` | Servlet | 自动注册 `Servlet` Bean |
| `perfHttpSessionManager` | Servlet | 会话管理 |
| `supportInterceptorRegistry` | **MVC** | 自动扫描 `MappedInterceptor` Bean（见 [12 篇](12-support-bridge.md#41-supportinterceptorregistry双类型扫描)——普通 `HandlerInterceptor` 不自动注册） |
| `supportHttpBodyCodecInterceptorRegistry` | **MVC** | 自动扫描 `@ControllerAdvice` 中的 `RequestBodyAdvice`/`ResponseBodyAdvice` |
| `modelAndViewReturnValueResolver` | **MVC**（`@ConditionalOnClass(name = "io.springperf.web.view.View")`） | `ModelAndView` 返回值处理 |
| `responseBodyEmitterReturnValueResolver` | **MVC** | 支持 `ResponseBodyEmitter`/`SseEmitter` |
| `webMvcConfigurerBridge` | **MVC** | 桥接 `WebMvcConfigurer` 实现 |

### 3.3 `FilterWrapper` 转换

`supportWebFilterRegistry`创建 `SupportWebFilterRegistry`，并注册 `AbstractFilterRegistrationBean` 的工厂方法 `createFilterWrapper`：

```java
// SpringWebServletAutoConfiguration.java
protected WebFilterRegistration createFilterWrapper(AbstractFilterRegistrationBean<?> filterRegistrationBean) {
    jakarta.servlet.Filter filter;
    try {
        filter = filterRegistrationBean.getFilter();
    } catch (IllegalArgumentException | IllegalStateException e) {
        if (filterRegistrationBean instanceof DelegatingFilterProxyRegistrationBean) {
            // 通过反射调用 getTargetBeanName() 获取代理目标 Bean 名
            String targetBeanName = resolveTargetBeanName(...);
            filter = applicationContext.getBean(targetBeanName, jakarta.servlet.Filter.class);
        }
    }
    FilterWrapper wrapper = new FilterWrapper(filter);
    // ... 读取 order 和 urlPatterns
}
```

关键点：`DelegatingFilterProxyRegistrationBean.getTargetBeanName()` 是 `protected` 方法，通过 `ReflectionUtils.findMethod` + `ReflectionUtils.makeAccessible` 反射调用。

---

## 四、Actuator 端点集成：`ActuatorEndpointAutoConfiguration`

### 4.1 条件与配置

`ActuatorEndpointAutoConfiguration` 使用 `@ConditionalOnClass({ExposableWebEndpoint.class, ApiVersion.class})`，仅在 `spring-boot-actuator` 在类路径时生效。同时通过 `@EnableConfigurationProperties`加载 `WebEndpointProperties` 和 `CorsEndpointProperties`。

### 4.2 组件定义

配置类定义了 7 个 Bean（后两个仅在配置了 `management.server.port` 时装配）：

| Bean | 说明 |
|------|------|
| `perfMappingDescriptionProvider` | 将框架路由暴露到 Actuator 的 `/actuator/mappings` |
| `endpointMediaTypes` | Actuator 端点媒体类型配置 |
| `webEndpointDiscoverer` | Spring Boot 标准的端点发现器，扫描 `@Endpoint`/`@WebEndpoint` |
| `perfExposeExcludePropertyEndpointFilter` | 读取 `management.endpoints.web.exposure` 配置 |
| `perfEndpointHandlerMapping` | 核心：将 Actuator 端点注册为框架路由 |

### 4.3 端点注册流程

`ActuatorEndpointHandlerMapping.initComponentPhase1()`是 Actuator 端点的注册入口（它自身是 `BaseWebComponent`，路由经 `ManagementMappingRegistry.registerMapping(...)` 注入，注册完成后显式触发 `buildOptimizerPipeline()` 构建优化器）：

1. 获取 `MappingRegistry`，读取 `WebEndpointProperties.getBasePath()`（默认 `/actuator`）。
2. 注册 CORS 配置（从 `CorsEndpointProperties` 读取）。
3. 注册 `LinksOperationInvoker`（`/actuator` 根路径，返回端点链接列表）。
4. 遍历 `WebEndpointsSupplier.getEndpoints()`，对每个端点的每个 `WebOperation`：
   - 构建 `OperationHandlerInvoker`（适配 `WebOperation` 调用为 `Invoker` 接口）。
   - 创建 `ActuatorPathMappingContext`（继承 `PathMappingContext`，含 `WebServerNamespace`）。
   - 调用 `registerRoute`，根据是否有管理端口注册到主 `MappingRegistry` 或管理端口 `MappingRegistry`。

### 4.4 管理端口隔离

`management.server.port` 配置时，`ManagementServerInfrastructure`创建独立的组件容器（`WebContext` 的副本），包含独立的 `DispatcherHandler`、`MappingRegistry` 和 `NettyHttpServer`。管理端口只处理 Actuator 端点，业务请求不进入管理端口，管理端口的负载不影响业务端口。

`management.server.port` 与 `server.port` 必须不同（`IllegalStateException` 校验）。

---

## 五、容器事件适配与 AOT 提示

> 主线面向纯 Spring Boot 3.5.x，**不含** SB4 事件适配桥接；4.x 事件适配由 `4.1.x` 分支承接。

### 5.1 为什么需要适配

Spring Boot 3 的事件类在 `org.springframework.boot.web.context` 包，Spring Boot 4 移到了 `org.springframework.boot.web.server.context` 包，且事件从具体类变为抽象类。框架需要在不破坏编译（"compile once, run anywhere"）的前提下兼容两个版本。

### 5.2 策略：按版本选择实现形态

两个版本无法共用一份实现，差别在**事件类如何拿到**：

| 分支 | 策略 |
|---|---|
| master（SB 3.5.x） | 直接 `extends WebServerInitializedEvent`（SB3 的具体类），编译期引用，无运行时技巧 |
| `4.1.x`（SB 4.x） | SB4 的 `WebServerInitializedEvent` 是**抽象类**，直接写一个子类并实现 `getApplicationContext()` 即可 |

> **历史注记**：`4.1.x` 早期为在同一份源码里兼顾两版，用过字符串形式的
> `@ConditionalOnClass` 做互斥守卫，并在 SB4 侧用 Spring 内嵌 ASM 在运行时生成事件子类
> （`Boot4WebServerInitializedEventBridge`，约 170 行）。**专用化后这两者都已移除**——
> 该分支只面向 SB4，事件类可编译期直接引用，无需条件守卫与字节码生成。

### 5.3 `PerfWebServerInitializedEvent`

`WebServerInitializedEventAutoConfiguration`在 `ApplicationReadyEvent` 事件中发射 `PerfWebServerInitializedEvent`：

```java
// WebServerInitializedEventAutoConfiguration.java
public ApplicationListener<ApplicationReadyEvent> webServerInitializedEventPublisher(
        NettyHttpServer nettyHttpServer, ApplicationContext applicationContext) {
    return event -> {
        if (nettyHttpServer.isRunning()) {
            WebServer webServer = new PerfWebServer(nettyHttpServer.getActualPort(), nettyHttpServer);
            applicationContext.publishEvent(new PerfWebServerInitializedEvent(webServer, applicationContext));
        }
    };
}
```

`PerfWebServerInitializedEvent` 通过 JDK 动态代理将 `AnnotationConfigApplicationContext`（非 `WebServerApplicationContext`）包装为 `WebServerApplicationContext` 接口——仅覆盖 `getWebServer()` 返回本框架的 `PerfWebServer`，其他方法委托给真实上下文。

这使 Spring Cloud 服务注册（Nacos/Eureka/Consul）等组件能正确感知服务器就绪。

> master 上它继承 SB3 的 `WebServerInitializedEvent`（具体类，直接 `extends` 即可）；
> `4.1.x` 上继承的是 SB4 的同名类——在 SB4 里它是**抽象类**，额外实现
> `getApplicationContext()`，其余相同。

### 5.4 GraalVM 可达性提示

`SpringWebRuntimeHints`实现 `RuntimeHintsRegistrar`，为事件路径所需的 JDK 动态代理和反射注册可达性提示：

```java
// SpringWebRuntimeHints.java
public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
    // 事件路径：JDK 动态代理包装 WebServerApplicationContext
    hints.proxies().registerJdkProxy(WebServerApplicationContext.class);
    hints.reflection().registerType(PerfWebServer.class, MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
    // ...
}
```

`@ImportRuntimeHints` 挂在事件自动配置类上，由 Spring AOT 构建期采集（JVM 运行时完全不触发，零影响）。

> **历史注记**：该类曾把 SB4 类型名写成字符串、用 `registerTypeIfPresent(classLoader, ...)` 按名条件注册，以免在 SB3 classpath 上解析缺失的类型。专用化后可直接引用——**该写法已删除**。

`SpringWebRuntimeHints` 还注册：
- 框架强依赖资源：`additional-spring-configuration-metadata.json`、`templates/`/`static/`/`META-INF/resources/`/`public/`（经 `FilePatternResourceHintsRegistrar` 按实际存在文件注册）。

### 5.5 用户控制器 AOT hints：`ControllerBeanFactoryInitializationAotProcessor`

框架用自有 `MappingRegistry`（`getBeansWithAnnotation(Controller.class)` + `getUniqueDeclaredMethods`）扫描 `@Controller`，Spring Boot AOT 只为 Spring MVC 的 `RequestMappingHandlerMapping` 自动生成 hints——**感知不到本框架控制器**。因此在 `META-INF/spring/aot.factories` 注册了 `BeanFactoryInitializationAotProcessor`：

```java
// ControllerBeanFactoryInitializationAotProcessor.processAheadOfTime(beanFactory)
// 1. beanFactory.getBeanNamesForAnnotation(Controller.class) → 目标类
// 2. beanFactory.getBeanNamesForAnnotation(ControllerAdvice.class) → @ControllerAdvice
// 3. getUniqueDeclaredMethods + @RequestMapping 过滤 → 处理方法
//    @ControllerAdvice: @ExceptionHandler / @InitBinder / @ModelAttribute 反射调用方法
// 4. applyTo: registerMethod(method, INVOKE) + 控制器/advice 类 INVOKE_*
//              + BindingReflectionHintsRegistrar + DTO DECLARED_FIELDS
//              + 泛型参数递归展开（ResponseEntity<Map<String, User>> → User）
```

`process-aot` 端到端效果（`spring-web-example-rest`）：`HealthController`/`UserController` 全部方法进入 `reflect-config.json` 的 `methods`（INVOKE）段，`User`/`ApiResult` DTO 注册字段/构造器 hints；`GlobalExceptionHandler`（`@RestControllerAdvice`）的 `handleValidation`/`handleIllegalArg`/`handleUnknown` 同样进入 `methods` 段。示例模块默认构建绑定 `process-aot`，原生编译用 `-Pnative`（`scripts/native-smoke-test.sh`，Linux + GraalVM）。该脚本在原生镜像启动后逐条请求两个控制器的全部端点，验证上述 hints 是运行期真正生效，而不只是构建期生成。

**Boot 4 原生工具链基线**：Spring Boot 4 要求 GraalVM **25+** 与 Native Build Tools **1.1.18+**；`process-aot` 生成的是统一 `reachability-metadata.json`，其中含 GraalVM 25 的 `typeReached` 条件。若用 GraalVM for JDK 17（native-image 23.x）构建，AOT 反射提示无法正确生效，启动时会因 `SpringFactoriesLoader` 无法实例化 `org.springframework.boot.web.server.context.ServerPortInfoApplicationContextInitializer` 而抛出 `ClassNotFoundException`——该类在 Boot 4.1 的 `spring-boot-web-server-4.1.0.jar` 中确实存在，失效的是工具链而非依赖或 AOT 提示本身。`.github/workflows/native-image.yml` 已按分支选择 GraalVM 版本（master/Boot 3.5.x 用 17，4.1.x/Boot 4 用 25），示例模块的 `native-maven-plugin` 随 Boot 4.1.4 BOM 对齐到 1.1.21，并在 `metadataRepository` 中显式锁定 `netty-common` = 4.2.19.Final、`netty-transport` = 4.2.1.Final 的元数据版本：NBT 1.1.21 默认元数据仓库（1.0.23）尚未收录 Netty 4.2.22，这两者会回落到 latest（Netty 5.0.0.Alpha2）元数据，与 4.2 的 `PlatformDependent0$5` 等条件类编号错配，导致原生运行时 `ReferenceCountUtil` 静态初始化失败（`oracle/graalvm-reachability-metadata#11228`）；上游在后续元数据中用 `default-for` 让未测试的 4.2.x 落到 4.2 元数据，稳定版收录 4.2.22 后即可移除该覆盖。**不要**从 AOT 元数据里删除该 initializer 的反射条目：它会掩盖真正的工具链问题，且该类仍由 Boot 自带 `spring.factories` 注册。NBT 1.1.18 在 Oracle GraalVM 25 下默认生成并挂载 `base_sbom.json` 为 `json:cyclonedx` 附件，`install` 阶段会因该文件生命周期不匹配而失败；native smoke 不需要该交付物，故 profile 设置 `skipBaseSBOM=true`，仓库级 SBOM 仍由 `ci.yml` 的 `cyclonedx:makeAggregateBom` 生成。

### 5.6 WebSocket 端点 AOT hints：`ServerEndpointBeanFactoryInitializationAotProcessor`

`spring-web-websocket` 模块经自身的 `aot.factories` 注册 `BeanFactoryInitializationAotProcessor`，为 Bean 发现的 `@ServerEndpoint` 端点注册反射 hints：

- 无参构造器（`INVOKE_DECLARED_CONSTRUCTORS`）——`JsrEndpointWebSocketHandler.getDeclaredConstructor().newInstance()`；
- `@OnOpen`/`@OnMessage`/`@OnClose`/`@OnError` 回调方法（`INVOKE`）——`setAccessible + invoke`。

与运行时 `JsrEndpointScanner` 的 native 守卫配套：native 下跳过 classpath 扫描、只走 Bean 发现，故 `@ServerEndpoint` 端点需显式注册为 Spring Bean。

---

## 六、生态集成

### 6.1 Spring Data 兼容

`SpringDataWebCompatibilityAutoConfiguration`解决 Spring Data Common 的 `ProjectingArgumentResolverRegistrar` 与框架的冲突。

问题根因：Spring Data 2.7.x 通过 `@ConditionalOnClass(WebMvcConfigurer.class)` 检测 Web 环境，框架的 `spring-web-mvc-support` 提供了 `WebMvcConfigurer` 同名 shim 接口，导致 `@EnableSpringDataWebSupport` 被触发，其内部 `BeanPostProcessor` 引用了 `RequestMappingHandlerAdapter.class`（Spring MVC 类），而框架不包含该类，导致 `NoClassDefFoundError`。

解决方案：`BeanDefinitionRegistryPostProcessor` 在 bean 定义阶段（实例化前）移除冲突的 `BeanPostProcessor`：

```java
// SpringDataWebCompatibilityAutoConfiguration.java
public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
    if (registry.containsBeanDefinition(BPP_BEAN_NAME)) {
        registry.removeBeanDefinition(BPP_BEAN_NAME);
        log.info("Removed ProjectingArgumentResolverRegistrar's BeanPostProcessor ...");
    }
}
```

Spring Data 的投影解析仍通过 `WebMvcConfigurerBridge` 桥接——`SpringDataWebConfiguration` 实现 `WebMvcConfigurer.addArgumentResolvers()`，与框架的 `WebMvcConfigurerBridge` 一起工作。

### 6.2 Spring Boot Admin (SBA)

`SpringBootAdminClientAutoConfiguration`在 SBA Client 在类路径时提供框架感知的 `PerfApplicationFactory`，替换 SBA 默认的 `DefaultApplicationFactory`/`ServletApplicationFactory`：

```java
// SpringBootAdminClientAutoConfiguration.java
@Bean @ConditionalOnMissingBean(ApplicationFactory.class)
public PerfApplicationFactory perfApplicationFactory(
        InstanceProperties instanceProperties,
        ManagementServerProperties managementServerProperties,
        ServerProperties serverProperties,
        WebEndpointProperties webEndpointProperties,
        Environment environment) { ... }
```

`PerfApplicationFactory` 从框架配置中自动计算 `serviceUrl`/`managementUrl`/`healthUrl`，无需依赖 Servlet 容器。`@AutoConfigureBefore` 确保本配置在 SBA 的 `AdminClientAutoConfiguration` 之前执行，优先使用框架的 `ApplicationFactory`。

### 6.3 OpenAPI / Swagger UI

`OpenApiAutoConfiguration`在 `springdoc-openapi` 在类路径时，注册 `OpenApiCustomizer` Bean，调用 `OpenApiAdapter` 将框架 `MappingRegistry` 中的路由写入 OpenAPI 文档。

`SwaggerUiAutoConfiguration`提供三个端点：

| 端点 | 说明 |
|------|------|
| `OpenApiDocController` | `/v3/api-docs`（OpenAPI 规范）、`/v3/api-docs/swagger-config`（Swagger UI 配置）、`/swagger-ui.html`（重定向到 `/swagger-ui/index.html`） |
| `swaggerUiResourceHandler` | 从 Swagger UI webjar 中提供静态资源（`/swagger-ui/**`） |

`OpenApiAdapter`遍历 `PathMappingContext` 列表，提取 HTTP 方法、路径参数、查询参数、返回值类型，构建 Swagger `PathItem`/`Operation` 对象。路径清理（`cleanPathForOpenApi`）处理框架特有的路径模式：`{name:regex}` → `{name}`、尾部 `**` → `/{any}`。

### 6.4 Batch 模块

`SpringWebBatchAutoConfiguration`在 `@BatchMapping` 在类路径时创建 `BatchRegistry` 并注册到 `WebContext`。内嵌 `MicrometerBatchMetricsConfiguration` 在 `MeterRegistry` 存在时提供 Micrometer 指标实现。

`MicrometerBatchMetrics`注册 9 个指标（Counter/Timer/DistributionSummary/Gauge），均按 `queue` Tag 区分（`batch.process.duration` 另带 `outcome=success/failure`）。每个队列的 Counter/Timer/Summary 用 `ConcurrentHashMap.computeIfAbsent` 缓存；**两个 Gauge 刻意不用 `computeIfAbsent`**——那会在持有 CHM bin 锁时调用 `MeterRegistry.register`，与 MeterRegistry 内部锁形成潜在死锁面，故改为「外部 map 先占位、注册动作在锁外执行」。详见 [13 篇](13-batch-module.md#六可观测性9-个-micrometer-指标)。

---

## 七、对比 Spring Boot MVC 自动配置

| 维度 | 本框架 starter | Spring Boot MVC starter |
|------|---------------|------------------------|
| 自动配置类数量 | 15 个 | 30+ 个（`spring-boot-autoconfigure`） |
| 核心 Server | `NettyHttpServer`（`SmartLifecycle`） | `TomcatServletWebServerFactory`（`WebServerFactory`） |
| 条件装配 | 全部 `@ConditionalOnClass` 字符串形式 | 同 Spring Boot 标准 |
| 应用上下文 | 非 Servlet 的 `AnnotationConfigApplicationContext`（AOT/native 下为 `GenericApplicationContext`） | `AnnotationConfigServletWebServerApplicationContext` |
| 生命周期驱动 | `NettyHttpServer.start()` → `WebContext.startLifecycle()` 三阶段（`WebContext` 不实现 `InitializingBean`，无 `afterPropertiesSet`） | `DispatcherServlet.onRefresh()` → `initStrategies()` |
| Filter 发现 | `SupportWebFilterRegistry` 自动注册 `jakarta.servlet.Filter` Bean（含 `@WebFilter` urlPatterns） | `FilterRegistrationBean` + `@Component`/`@WebFilter` |
| 拦截器发现 | `SupportInterceptorRegistry` 自动注册 `MappedInterceptor` Bean（普通 `HandlerInterceptor` 不自动注册，需经 `addInterceptors`） | `WebMvcConfigurer.addInterceptors()` |
| 线程池 | 默认 `default` 业务池；`@RunInPool(EVENTLOOP)` 或 `pool.default-execute-mode=eventloop` 切 EventLoop | 默认 `Tomcat` 线程池 |
| Actuator 集成 | 自定义 `ActuatorEndpointHandlerMapping`（WebComponent 生命周期） | `WebMvcEndpointHandlerMapping`（Spring MVC） |
| 管理端口 | 独立 `NettyHttpServer` + 独立 `WebContext` | 独立 `Tomcat` + `WebMvcEndpointHandlerMapping` |
| OpenAPI 集成 | 自定义 `OpenApiAdapter` 遍历 `MappingRegistry` | SpringDoc 自动扫描 `RequestMappingHandlerMapping` |
| SBA 集成 | 自定义 `PerfApplicationFactory` | `ServletApplicationFactory` |
| Spring Data 兼容 | `BeanDefinitionRegistryPostProcessor` 移除冲突 BPP | 原生支持（`RequestMappingHandlerAdapter` 存在） |
| 事件适配 | JDK 动态代理包装 `WebServerApplicationContext` | 由容器自身发出 |
| GraalVM 支持 | `RuntimeHintsRegistrar` 条件注册 | `RuntimeHintsRegistrar` + AOT 构建期 |
| 冲突检测 | `BeanFactoryPostProcessor` 早期检测 `DispatcherServlet` | 无（Tomcat 是默认） |

**核心差异**：Spring Boot MVC 的自动配置围绕 `DispatcherServlet` 和 Servlet 容器（Tomcat/Undertow/Jetty）展开，30+ 个配置类覆盖了数据源、事务、安全、验证等企业级功能。本框架的 starter 只有 15 个配置类，聚焦于**让 Netty 框架在 Spring Boot 容器中"开箱即用"**，以及**与 Spring 生态主要组件（Actuator、SBA、OpenAPI、Spring Data）的桥接**。框架的模块化设计（`spring-web` / `spring-web-view` / `spring-web-servlet` / `spring-web-mvc-support` / `spring-web-batch`）通过条件注解自然映射到自动配置的开关——用户只需要引入对应模块的依赖，相关配置自动激活。

---

## 八、小结：starter 模块的克制在哪里

回到引子的问题：40+ 个核心组件如何被 Spring Boot 自动装配？

1. **15 个自动配置类分工明确** → 核心（`SpringWebAutoConfiguration`）、桥接（`SpringWebServletAutoConfiguration` 与 `SpringWebMvcSupportAutoConfiguration`）、Actuator（`ActuatorEndpointAutoConfiguration`）、视图（`SpringWebViewAutoConfiguration` / `JspViewAutoConfiguration` / `SpringWebViewExchangeAutoConfiguration`）、生态集成（OpenAPI/SBA/Spring Data/Batch/属性刷新），各司其职，条件注解自然隔离。
2. **`WebContext` 驱动生命周期** → `NettyHttpServer.start()`（`SmartLifecycle` 最后启动）触发 `WebContext.startLifecycle()` 三阶段；`WebContext` 不实现 `InitializingBean`，没有 `afterPropertiesSet`（早期版本的留空覆写已删除）。
3. **`ActuatorEndpointHandlerMapping` 通过 `WebComponent` 生命周期注册路由** → Phase 1 扫描 Actuator 端点，Phase 2 触发路由优化器，与管理端口基础设施无缝集成。
4. **事件适配** → JDK 动态代理包装 `WebServerApplicationContext` 后发射 `PerfWebServerInitializedEvent`，`RuntimeHintsRegistrar` 注册 GraalVM 可达性提示。
5. **生态桥接** → `FilterWrapper` 转换 `jakarta.servlet.Filter`，`WebMvcConfigurerBridge` 桥接 `WebMvcConfigurer`，`OpenApiAdapter` 遍历 `MappingRegistry`，`PerfApplicationFactory` 替换 SBA 默认工厂。
6. **冲突检测** → `BeanFactoryPostProcessor` 在容器初始化早期检测 `spring-boot-starter-web` 冲突，`BeanDefinitionRegistryPostProcessor` 移除 Spring Data 的冲突 BPP。

这一层的克制体现在：**不重复造 Spring Boot 的轮子，也不为了"自动配置"引入复杂的条件逻辑。** 15 个配置类每个都只做一件事——创建核心 Bean、桥接 Support 模块、集成 Actuator、适配生态组件。条件注解用的都是 `@ConditionalOnClass` 字符串形式（不触发类加载），`@ConditionalOnMissingBean` 允许用户覆盖。`PerfWebServer` 只有 3 个方法（`start`/`stop`/`getPort`），`WebServerApplicationContextFactory` 只有 4 行——"足够简单到不需要文档"的接口，是本框架的设计哲学在自动配置层的体现。

---

> **下一篇**：[15 · 性能优化全览](15-performance-optimizations.md)——零反射、零分配、零锁、线程切换优化：从 JSON 序列化到 EventLoop 绑定的完整性能策略。
