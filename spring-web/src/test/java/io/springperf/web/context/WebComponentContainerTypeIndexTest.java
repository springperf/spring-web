package io.springperf.web.context;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

/**
 * 锁定类型索引（单命中快路径 / 未命中负缓存）的语义：注册后必须失效，且扫描期间发生过注册时不得发布。
 * <p>
 * 后一条是回归保护：旧实现把扫描结果无条件写进索引，若扫描期间另一线程注册/销毁了组件，旧结论
 * （尤其是 {@code NO_COMPONENT} 负缓存）会把已注册组件永久挡在索引外。
 * </p>
 */
class WebComponentContainerTypeIndexTest {

    @Test
    void singleHitIsCachedAndStaysResolvable() {
        WebComponentContainer container = new WebComponentContainer();
        Foo foo = new Foo("foo");
        container.registerWebComponent(foo);

        assertSame(foo, container.getWebComponent(Foo.class));
        assertSame(foo, container.getWebComponent(Foo.class), "第二次读取走索引快路径，结果一致");
    }

    @Test
    void negativeResultIsCachedAndInvalidatedOnRegister() {
        WebComponentContainer container = new WebComponentContainer();
        assertNull(container.getWebComponent(Foo.class));
        assertNull(container.getWebComponent(Foo.class), "未命中同样被缓存");

        Foo foo = new Foo("foo");
        container.registerWebComponent(foo);
        assertSame(foo, container.getWebComponent(Foo.class), "注册必须使负缓存失效");
    }

    @Test
    void staleGenerationResultIsNotPublished() {
        WebComponentContainer container = new WebComponentContainer();
        long staleGeneration = container.typeIndexGeneration();
        Foo concurrent = new Foo("concurrent");

        // 模拟「扫描已开始 → 另一线程完成注册」：代际前进后，旧结论不得写入索引。
        container.registerWebComponent(new Bar());
        container.publishPrimary(Foo.class, concurrent, staleGeneration);

        assertNull(container.getWebComponent(Foo.class), "陈旧代际的扫描结论必须被丢弃");
    }

    @Test
    void multiHitKeepsOrderSemantics() {
        WebComponentContainer container = new WebComponentContainer();
        Foo low = new Foo("low");
        low.order = 10;
        Foo high = new Foo("high");
        high.order = 1;
        container.registerWebComponent(low);
        container.registerWebComponent(high);

        assertSame(high, container.getWebComponent(Foo.class), "多命中按 @Order 取首，且不入单命中索引");
    }

    @Test
    void concurrentRegisterAndLookupKeepsFinalStateVisible() throws Exception {
        WebComponentContainer container = new WebComponentContainer();
        int readers = 4;
        ExecutorService pool = Executors.newFixedThreadPool(readers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(readers);
        try {
            for (int i = 0; i < readers; i++) {
                pool.execute(() -> {
                    try {
                        start.await();
                        for (int j = 0; j < 2_000; j++) {
                            container.getWebComponent(Foo.class);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            Foo foo = new Foo("foo");
            container.registerWebComponent(foo);

            done.await(10, TimeUnit.SECONDS);
            assertSame(foo, container.getWebComponent(Foo.class), "并发读不得把注册结果挡在索引外");
        } finally {
            pool.shutdownNow();
        }
    }

    static class Foo extends BaseWebComponent {

        private final String name;

        int order = 0;

        Foo(String name) {
            this.name = name;
        }

        @Override
        public String getComponentName() {
            return "foo-" + name;
        }

        @Override
        public int getOrder() {
            return order;
        }
    }

    static class Bar extends BaseWebComponent {

        @Override
        public String getComponentName() {
            return "bar";
        }
    }
}
