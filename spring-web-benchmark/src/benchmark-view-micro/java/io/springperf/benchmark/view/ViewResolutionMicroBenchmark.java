package io.springperf.benchmark.view;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import io.springperf.web.http.WebServerHttpRequest;
import io.springperf.web.http.WebServerHttpResponse;
import io.springperf.web.view.View;
import io.springperf.web.view.ViewResolver;
import io.springperf.web.view.ViewResolverRegistry;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * {@link ViewResolverRegistry#resolve(String, WebServerHttpRequest)} 协商热路径微基准。
 * <p>
 * 用同一份基准分别在优化前后构建的 {@code spring-web-view/target/classes} 上运行，比较不同 Accept/后缀场景下的
 * 平均耗时与 {@code -prof gc} 分配量。{@link WebServerHttpRequest} 用 JDK 动态代理仅实现 resolve 会访问的
 * {@code getLocale()} / {@code getHeaders()}，解析器为返回固定 View 的轻量实现，避免 Mockito 开销干扰。
 * </p>
 */
@State(Scope.Thread)
@BenchmarkMode({ Mode.AverageTime, Mode.Throughput })
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(2)
public class ViewResolutionMicroBenchmark {

    @Param({ "jsonHit", "xmlMissJsonHit", "rawNoMatch", "browserFallback", "threeSuffixesMissToRaw" })
    public String scenario;

    private ViewResolverRegistry registry;
    private WebServerHttpRequest request;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        registry = new ViewResolverRegistry();
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_JSON, "json");
        registry.registerMediaTypeSuffix(MediaType.APPLICATION_XML, "xml");

        Set<String> misses = new HashSet<>();
        HttpHeaders headers = new HttpHeaders();
        switch (scenario) {
            case "jsonHit":
                headers.setAccept(java.util.Collections.singletonList(MediaType.APPLICATION_JSON));
                break;
            case "xmlMissJsonHit":
                headers.setAccept(MediaType.parseMediaTypes("application/xml;q=0.9,application/json;q=0.4"));
                misses.add("home.xml");
                break;
            case "rawNoMatch":
                headers.setAccept(MediaType.parseMediaTypes("text/html"));
                break;
            case "browserFallback":
                headers.setAccept(MediaType.parseMediaTypes(
                        "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"));
                misses.add("home.xml");
                break;
            case "threeSuffixesMissToRaw":
                registry.registerMediaTypeSuffix(MediaType.APPLICATION_XHTML_XML, "xhtml");
                headers.setAccept(MediaType.parseMediaTypes(
                        "application/xhtml+xml;q=0.9,application/xml;q=0.8,application/json;q=0.7"));
                misses.add("home.xhtml");
                misses.add("home.xml");
                misses.add("home.json");
                break;
            default:
                throw new IllegalArgumentException("unknown scenario: " + scenario);
        }

        ViewResolver resolver = new MissAwareViewResolver(misses);
        Field resolversField = ViewResolverRegistry.class.getDeclaredField("resolvers");
        resolversField.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<ViewResolver> resolvers = (List<ViewResolver>) resolversField.get(registry);
        resolvers.add(resolver);

        request = (WebServerHttpRequest) Proxy.newProxyInstance(WebServerHttpRequest.class.getClassLoader(),
                new Class<?>[] { WebServerHttpRequest.class }, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getLocale":
                            return Locale.US;
                        case "getHeaders":
                            return headers;
                        case "toString":
                            return "bench-request";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new UnsupportedOperationException("unexpected request call: " + method.getName());
                    }
                });
    }

    @Benchmark
    public View resolve() {
        return registry.resolve("home", request);
    }

    private static final class MissAwareViewResolver implements ViewResolver {

        private static final View VIEW = new View() {
            @Override
            public String getContentType() {
                return "text/html";
            }

            @Override
            public void render(Map<String, ?> model, WebServerHttpRequest req, WebServerHttpResponse resp) {
            }
        };

        private final Set<String> misses;

        private MissAwareViewResolver(Set<String> misses) {
            this.misses = misses;
        }

        @Override
        public View resolveViewName(String viewName, Locale locale, WebServerHttpRequest req) {
            return misses.contains(viewName) ? null : VIEW;
        }
    }
}
