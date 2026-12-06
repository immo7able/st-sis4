package kz.kbtu.sis4.shop;

import com.github.benmanes.caffeine.cache.stats.CacheStats;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Server-side view of one load level, for the report.
 * POST /internal/stats/reset marks the start of a level; GET /internal/stats returns
 * what happened since then. Counters come from Micrometer (Hikari, Tomcat) and Caffeine;
 * peaks come from sampling the pool and Tomcat every 20 ms.
 */
@RestController
public class StatsController {

    private final MeterRegistry registry;
    private final HikariDataSource dataSource;
    private final CacheManager cacheManager;
    private final OrderService orderService;

    private final AtomicInteger maxPending = new AtomicInteger();
    private final AtomicInteger maxActive = new AtomicInteger();
    private final AtomicInteger maxBusyThreads = new AtomicInteger();
    private volatile Snapshot baseline = new Snapshot(0, 0, 0, 0, 0, 0, 0);
    private volatile long resetAt = System.currentTimeMillis();

    record Snapshot(long acquireCount, double acquireMs, double timeouts,
                    long cacheHits, long cacheMisses, long orders, double lockWaitMs) {}

    public StatsController(MeterRegistry registry, HikariDataSource dataSource,
                           CacheManager cacheManager, OrderService orderService) {
        this.registry = registry;
        this.dataSource = dataSource;
        this.cacheManager = cacheManager;
        this.orderService = orderService;
    }

    private Snapshot now() {
        Timer acquire = registry.find("hikaricp.connections.acquire").timer();
        Counter timeouts = registry.find("hikaricp.connections.timeout").counter();
        CacheStats cs = ((CaffeineCache) cacheManager.getCache("products")).getNativeCache().stats();
        return new Snapshot(
                acquire == null ? 0 : acquire.count(),
                acquire == null ? 0 : acquire.totalTime(TimeUnit.MILLISECONDS),
                timeouts == null ? 0 : timeouts.count(),
                cs.hitCount(), cs.missCount(), orderService.orders(), orderService.lockWaitMs());
    }

    @Scheduled(fixedRate = 20)
    void sample() {
        var pool = dataSource.getHikariPoolMXBean();
        if (pool != null) {
            maxPending.accumulateAndGet(pool.getThreadsAwaitingConnection(), Math::max);
            maxActive.accumulateAndGet(pool.getActiveConnections(), Math::max);
        }
        Gauge busy = registry.find("tomcat.threads.busy").gauge();
        if (busy != null) maxBusyThreads.accumulateAndGet((int) busy.value(), Math::max);
    }

    @PostMapping("/internal/stats/reset")
    public Map<String, Object> reset() {
        baseline = now();
        resetAt = System.currentTimeMillis();
        maxPending.set(0);
        maxActive.set(0);
        maxBusyThreads.set(0);
        return Map.of("reset", true);
    }

    @GetMapping("/internal/stats")
    public Map<String, Object> stats() {
        Snapshot n = now(), b = baseline;
        long acquires = n.acquireCount() - b.acquireCount();
        long hits = n.cacheHits() - b.cacheHits(), misses = n.cacheMisses() - b.cacheMisses();

        Map<String, Object> pool = new LinkedHashMap<>();
        pool.put("size", dataSource.getMaximumPoolSize());
        pool.put("timeoutMs", dataSource.getConnectionTimeout());
        pool.put("acquired", acquires);
        pool.put("meanAcquireMs", acquires == 0 ? 0 : (n.acquireMs() - b.acquireMs()) / acquires);
        pool.put("timeouts", (long) (n.timeouts() - b.timeouts()));
        pool.put("maxActive", maxActive.get());
        pool.put("maxPending", maxPending.get());

        Map<String, Object> cache = new LinkedHashMap<>();
        cache.put("hits", hits);
        cache.put("misses", misses);
        cache.put("hitRatio", hits + misses == 0 ? 0 : (double) hits / (hits + misses));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("seconds", (System.currentTimeMillis() - resetAt) / 1000.0);
        out.put("dbPool", pool);
        out.put("cache", cache);
        out.put("tomcat", Map.of("maxBusyThreads", maxBusyThreads.get()));
        out.put("orders", n.orders() - b.orders());
        out.put("inventoryLockWaitMs", n.lockWaitMs() - b.lockWaitMs());
        return out;
    }
}
