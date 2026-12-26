> English | [中文](README_CN.md)

# Spring WebPerf

A high-performance Netty-based web framework, compatible with the Spring MVC programming model.

[![CI](https://github.com/springperf/spring-web/actions/workflows/ci.yml/badge.svg)](https://github.com/springperf/spring-web/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.springperf/spring-web)](https://central.sonatype.com/artifact/io.github.springperf/spring-web)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE.md)
[![Throughput](https://img.shields.io/badge/Throughput-1.45~12.6x_vs_Spring_MVC-brightgreen?style=flat-square)](docs/en/benchmark.md)
[![SSE](https://img.shields.io/badge/SSE-7.7x_under_high_concurrency-blue?style=flat-square)](docs/en/benchmark.md)

---

## Performance at a Glance

<p align="center">
<img src="docs/images/perf-benchmark-en.svg" alt="Performance Benchmark Chart"/>
</p>

> perf leads in all **7 APIs × 3 concurrency levels** vs Spring MVC (Tomcat/Undertow) and WebFlux. json p50 at 16 threads is just **69%** of Tomcat, allocation per request **43%** of it, and heap at 4 threads is **24MB** (the lowest in this comparison). These figures come from a single JMH snapshot (2026-08, in-process); see the [full benchmark report](docs/en/benchmark.md) for the test environment and comparison framework versions.
>
> [Full Benchmark Report](docs/en/benchmark.md) · [Performance Principles](docs/en/performance-principles.md)

> **Why this approach?** — A three-layer argument: why batching beats non-blocking, why CPU optimization is the next frontier, and why combining both is the complete solution.
>
> [The Complete Path to High-Performance Java Web →](docs/en/philosophy.md)

---

## Origin

> During performance testing in a 1c1g environment, the same business logic (device data ingestion + validation + Redis/ClickHouse writes) achieved ~**15,000** TPS on the Kafka consumer side, but less than **4,000** TPS on the Spring MVC endpoint. CPU hotspot analysis revealed that the Spring MVC framework itself consumed the majority of CPU cycles — parameter resolution, route matching, reflective invocation — overhead unrelated to business logic yet dominating performance. Spring WebFlux exhibited similar framework-level costs.
>
> This raised a question: what if we eliminated all unnecessary runtime overhead from the mainstream Spring MVC feature set? How much could performance improve?
>
> **Spring WebPerf was born from this question.** Goal: maximize web framework performance while reusing the mainstream Spring programming model.
>
> [View Benchmark Report](docs/en/benchmark.md) · [Performance Principles](docs/en/performance-principles.md) · [Full Origin Story](docs/en/overview.md) · [Changelog](docs/en/changelog.md) · [Breaking Changes](docs/en/breaking-changes.md)

---

## Introduction

Spring WebPerf is a high-performance web framework built on **Netty 4**, designed as a high-performance alternative to Spring MVC. It preserves the familiar Spring programming model (annotation-driven, dependency injection, interceptors, etc.), but resolves routing and handler metadata at startup and invokes controllers via MethodHandle/ASM instead of runtime reflection, delivering higher throughput and lower resource consumption while staying compatible with the Spring ecosystem.

---

## Key Features

- **High Performance** — Routing and handler metadata are pre-resolved at startup (some argument resolvers and interceptor/filter chains are lazily cached on the first request); controller invocation uses MethodHandle/ASM instead of runtime reflection; O(1) HashMap routing for exact paths; GC-friendly design
- **Netty-Driven** — Built on Netty 4 event-driven I/O; requests execute on the `default` business thread pool by default to protect the EventLoop, with method-level `@RunInPool` to schedule to a custom pool or directly to the EventLoop as needed
- **Spring Ecosystem Compatible** — Supports `@RestController`, `@RequestMapping`, `@Validated`, `@ExceptionHandler`, `HandlerInterceptor`, and other Spring annotations and abstractions — most controller code needs no changes; see the [Migration Guide](docs/en/quickstart.md) for the exceptions and the `spring-webmvc` coexistence restriction below
- **Async Native** — Built-in support for DeferredResult, Callable, SseEmitter, StreamEmitter, Reactive Streams; SSE throughput reaches 12.63x of Spring MVC at 4 threads / 7.72x at 16 threads
- **Batch Processing** — Disruptor-based request aggregation that transparently merges concurrent requests into batch operations; with a batching window enabled, IO-bound workloads can gain several times the throughput (a 2ms batching window is on by default — tune or disable `batchWindowMillis` per the [batch guide](docs/en/batch.md)). Supports backpressure strategies, wait strategies, and thread pool isolation
- **Extensible** — SPI at every key juncture: argument resolvers, return value handlers, codec interceptors, filters, interceptors
- **Ecosystem Bridge** — `spring-web-servlet` bridges Servlet `Filter` / `Servlet` / `HttpSession` / JSP; `spring-web-mvc-support` bridges Spring MVC `HandlerInterceptor`, `RequestBodyAdvice` / `ResponseBodyAdvice`
- **Server-Side Rendering** — Optional `spring-web-view` module adds Thymeleaf / FreeMarker / Beetl template rendering; `@Controller` + `Model` + view-name programming model matches Spring MVC
- **Actuator Integration** — Supports Spring Boot Actuator with optional standalone management port

---

## Quick Start

### 1. Add Dependency

```xml
<dependency>
    <groupId>io.github.springperf</groupId>
    <artifactId>spring-boot-starter-web</artifactId>
    <version>${spring-web.version}</version>
</dependency>
```

### 2. Write a Controller

```java
@RestController
@RequestMapping("/api")
public class HelloController {

    @GetMapping("/hello/{name}")
    public String hello(@PathVariable String name) {
        return "Hello, " + name;
    }

    @PostMapping("/echo")
    public ApiResult<?> echo(@RequestBody Map<String, Object> body) {
        return ApiResult.success(body);
    }
}
```

### 3. Start

```java
@SpringBootApplication
public class Application {
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
```

### 4. Configuration

```yaml
server:
  port: 8080
  servlet:
    context-path: /api               # Application context path (optional)
  http:
    max-content-length: 5242880      # Max request body, default 4MB
    timeout: 15000                   # Request timeout, default 60s (milliseconds)
management:
  server:
    port: 8081                       # Actuator standalone management port (optional)
```

> See [Configuration Reference](docs/en/configuration.md) for the full list.
>
> Migrating from Spring Boot (Spring MVC)? See the [Migration Guide](docs/en/quickstart.md).
>
> Migrating from Spring AI? See the [AI Integration Guide](docs/en/ai-guide.md).

---

## Benchmark

> Full report: [Benchmark Document](docs/en/benchmark.md)
> Performance analysis: [Performance Principles](docs/en/performance-principles.md)

JMH benchmark results on JDK 17 + G1GC (1GB heap, 4 threads):

| API | perf throughput | vs Spring MVC (Tomcat) | vs Spring MVC (Undertow) | vs WebFlux |
|-----|---------------|-----------|-------------|-------------|
| json | **37,508** ops/s | **1.88x** | **1.92x** | **2.07x** |
| get | **38,538** ops/s | **2.26x** | **2.19x** | **2.49x** |
| bytes | **42,017** ops/s | **1.56x** | **1.52x** | **1.69x** |
| valid | **35,949** ops/s | **1.79x** | **1.81x** | **2.04x** |
| async | **40,501** ops/s | **2.12x** | **2.31x** | **1.67x** |
| bytesLarge | **18,250** ops/s | **1.82x** | **1.45x** | **1.55x** |
| sse | **13,323** ops/s | **12.63x** | — | **5.08x** |

The perf framework delivers **1.45\~12.6x** throughput over Servlet containers, with **0.10\~0.11ms** p50 latency (lowest in this comparison). SSE reaches **12.63x** of Spring MVC at 4 threads and **7.72x** at 16 threads. See [full comparison report](docs/en/benchmark.md).

---

## Comparison with Spring MVC

| Dimension | WebPerf | Spring MVC (Tomcat) |
|-----------|-----------|---------------------|
| Engine | Netty 4.2.22.Final | Spring MVC 6.1.15 + Tomcat 10.1.33 (Undertow 2.3.17.Final) |
| Throughput (json 4t) | **37,508** ops/s | 19,900 ops/s (1.88x) |
| P50 Latency (bytes 4t) | **0.10ms** | 0.15ms |
| Steady-state heap (4t) | **24MB** | 26MB |

> **Benchmark snapshot.** The figures above come from a single JMH run (JDK 17 + G1GC, 1GB heap); the comparison containers are version-managed by Spring Boot 3.2.12 (Spring Framework 6.1.15, Tomcat 10.1.33, Undertow 2.3.17.Final). The Netty version listed for WebPerf is the framework's current one (4.2.22.Final), while the four comparison containers were pinned at the time of that run — see the [full benchmark report](docs/en/benchmark.md#framework-versions) for the exact matrix and how to reproduce it.

| I/O model | Netty non-blocking transport + EventLoop | Servlet blocking I/O + container threads |
| Thread model | EventLoop direct or `@RunInPool` on-demand | Fixed container thread pool |
| Method invocation | ASM / MethodHandle (~10-30ns) | `Method.invoke()` reflection (~200ns) |
| Argument resolution | Startup validation + first-request lazy resolver caching, then indexed direct calls | Per-request iteration + `synchronized` cache |
| Routing | O(1) HashMap multi-level optimizer | `AntPathMatcher` linear traversal |
| Servlet API | Bridged via `spring-web-servlet` | Native |
| Actuator | Native | Native |

---

## Version Selection

This project manages three branches: one mainline (Spring Boot 3.5.x) and two downstream
adaptation branches. Minimum supported: **Spring Boot 2.7.x**.

| Branch | Spring Boot | Spring Framework | JDK | Servlet API | Status |
|--------|------------|----------------|-----|-------------|--------|
| `2.7.x` | **2.7.x** (validated on 2.7.18) | 5.3.x | 8 / 11 / 17 | javax.servlet 4.0 | Downstream adaptation (synced from master) |
| `master` | **3.5.x** | 6.2.x | 17 / 21 / 25 | jakarta.servlet 6.0 | **Development baseline** (no Spring Boot 4 code) |
| `4.1.x` | 4.0.x ~ 4.2.x (default 4.1) | 7.0.x / 7.1.x | 17 / 21 / 25 | jakarta.servlet 6.0 | Downstream adaptation (synced from master) |

> The `2.7.x` branch targets **Spring Boot 2.7.x** (validated on 2.7.18). See
> [Version Compatibility](docs/en/compatibility.md) for the version matrix and supported range.

> The `4.1.x` branch has its own project version, independent of the mainline; `4.1.7` and `4.1.8` are already released, and `4.1.9` is the current target release (expected 2026-12-28). Its `spring-boot.version` (Boot 4.1.4 in that branch) is unrelated to the project version.
>
> See [Version Compatibility](docs/en/compatibility.md) for version floor notes, branch recommendations, and detailed compatibility information.

---

## Modules

| Module | Description |
|--------|-------------|
| `spring-web` | Core: Netty server, request dispatch, mapping registration, exception handling |
| `spring-web-view` | View rendering: Thymeleaf / FreeMarker / Beetl template engines (optional) ¹ |
| `spring-web-servlet` | Servlet bridge: `Filter`, `Servlet`, `HttpSession`, JSP — zero Spring MVC dependency |
| `spring-web-mvc-support` | Spring MVC compatibility: `HandlerInterceptor`, `View` adapters, etc. ² |
| `spring-web-websocket` | WebSocket support: Spring WebSocket + Netty |
| `spring-web-batch` | Batch processing: high-performance message aggregation via Disruptor |
| `spring-boot-starter-web` | Spring Boot Starter: auto-configuration, Actuator support |
| `spring-web-test` | Integration tests |
| `spring-web-support-test` | Bridge-layer compatibility tests |
| `spring-web-benchmark` | JMH benchmarks + report generator (5 stacks: perf / perf-support / tomcat / undertow / webflux) |
| `spring-web-examples` | Usage examples for various scenarios |
| `coverage-aggregate` | Test coverage aggregation (not for consumers) |

> ¹ View rendering usage and Spring MVC differences: [View Rendering](docs/en/view.md).
>
> ² Some classes in the `spring-web-mvc-support` module use `org.springframework.web.servlet` package paths (e.g., `HandlerInterceptor`), intentionally matching Spring WebMVC's official package paths — code written against Spring MVC interfaces can run without import changes. However, this means the module and `spring-webmvc` **cannot coexist** — having both on the classpath will cause class conflicts at runtime. Under Java 9+ module system this also triggers split package errors. Choose one or the other. Users who only need Servlet compatibility should depend on `spring-web-servlet` only, which keeps `org.springframework.web.servlet.*` classes off the classpath.
>
> Further reading: [Modules](docs/en/modules.md) · [Extension Points](docs/en/extensions.md) · [Advanced Topics](docs/en/advanced.md)

---

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

---

## License

[Apache License 2.0](LICENSE.md)
