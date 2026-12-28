package io.springperf.web.support.servlet.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ObjectInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 双实例共享 store-dir 的落盘契约（P2-B）：写锁是实例级的，跨实例靠每次写入唯一的 {@code <id>.<random>.tmp} + {@code ATOMIC_MOVE} 保证目标文件完整。 曾经固定
 * {@code <id>.tmp}：两实例并发写会交错覆盖同一临时文件，落盘可能出现 owner/version 混合（CI 已复现），本测试同时钉住该回归。
 */
class FileHttpSessionStorageMultiInstanceTest {

    @TempDir
    Path tempDir;

    /**
     * 两个实例各自从同一目录恢复同一 id，持有不同的数据对象与不同的写锁；并发落盘后目标文件必须是其中一方的完整版本， 不能出现半写混合（owner / version / filler 三者必须同属一次写入）。
     */
    @Test
    void twoInstances_concurrentSaveSameId_finalFileIsOneCompleteVersion() throws Exception {
        FileHttpSessionStorage first = new FileHttpSessionStorage(tempDir);
        try {
            HttpSessionData dataA = first.createSession();
            String id = dataA.getId();
            dataA.setMaxInactiveInterval(3600);
            writeVersion(dataA, "A", 0);
            first.saveSession(dataA);

            // 第二实例从共享目录恢复同一 id：两个实例各有独立内存 map 与独立条带锁
            FileHttpSessionStorage second = new FileHttpSessionStorage(tempDir);
            try {
                HttpSessionData dataB = second.getSession(id);
                assertNotNull(dataB, "第二实例应能从共享 store-dir 恢复同一会话");

                int rounds = 60;
                CyclicBarrier start = new CyclicBarrier(2);
                ExecutorService pool = Executors.newFixedThreadPool(2);
                try {
                    for (int i = 0; i < rounds; i++) {
                        int round = i;
                        Future<?> a = pool.submit(() -> {
                            start.await();
                            writeVersion(dataA, "A", round);
                            first.saveSession(dataA);
                            return null;
                        });
                        Future<?> b = pool.submit(() -> {
                            start.await();
                            writeVersion(dataB, "B", round);
                            second.saveSession(dataB);
                            return null;
                        });
                        a.get(10, TimeUnit.SECONDS);
                        b.get(10, TimeUnit.SECONDS);
                    }
                } finally {
                    pool.shutdownNow();
                }

                Path file = tempDir.resolve(id + ".session");
                HttpSessionData restored;
                try (ObjectInputStream ois = new ObjectInputStream(Files.newInputStream(file))) {
                    restored = (HttpSessionData) ois.readObject();
                }
                String owner = (String) restored.getAttribute("owner");
                assertTrue("A".equals(owner) || "B".equals(owner), "ATOMIC_MOVE 应保证目标文件是某一方的完整版本，实际 owner=" + owner);
                String version = (String) restored.getAttribute("version");
                assertNotNull(version, "不得出现半写导致的属性缺失");
                assertTrue(version.startsWith(owner + "-"), "version 与 owner 必须同属一次写入: " + owner + " / " + version);
                String filler = (String) restored.getAttribute("filler");
                assertNotNull(filler, "filler 不得缺失");
                assertTrue(filler.chars().allMatch(c -> c == owner.charAt(0)), "filler 不得半写混合");
                assertFalse(Files.exists(tempDir.resolve(id + ".tmp")), "原子写后不应残留 tmp");
            } finally {
                second.shutdown();
            }
        } finally {
            first.shutdown();
        }
    }

    private static void writeVersion(HttpSessionData data, String owner, int round) {
        data.setAttribute("owner", owner);
        data.setAttribute("version", owner + "-" + round);
        char[] chars = new char[8192];
        Arrays.fill(chars, owner.charAt(0));
        data.setAttribute("filler", new String(chars));
    }

    /** 启动清扫只删超过 1 小时冷却期的 tmp；另一实例正在写的 tmp 必须保留。 */
    @Test
    void secondInstanceStartup_keepsFreshTmpWrittenByOtherInstance() throws Exception {
        FileHttpSessionStorage first = new FileHttpSessionStorage(tempDir);
        FileHttpSessionStorage second = null;
        try {
            HttpSessionData data = first.createSession();
            data.setMaxInactiveInterval(3600);
            first.saveSession(data);
            Path tmp = tempDir.resolve(data.getId() + ".tmp");
            Files.write(tmp, new byte[] { 1, 2, 3 });
            Files.setLastModifiedTime(tmp, FileTime.fromMillis(System.currentTimeMillis()));

            second = new FileHttpSessionStorage(tempDir);
            assertTrue(Files.exists(tmp), "启动清扫不得删除另一实例刚写入的 tmp（1 小时冷却）");
            assertEquals(3, Files.size(tmp), "tmp 内容不得被启动清扫改动");
        } finally {
            first.shutdown();
            if (second != null) {
                second.shutdown();
            }
        }
    }
}
