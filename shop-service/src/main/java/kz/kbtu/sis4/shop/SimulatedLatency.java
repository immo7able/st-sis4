package kz.kbtu.sis4.shop;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Makes a query "slow" while its DB connection is held, so the connection pool is the
 * resource that runs out - as it does in most real services.
 *
 * On Windows, Thread.sleep is rounded up to whole timer ticks (~15.6 ms), so the
 * configured values sit just under tick multiples. See tools/SleepCheck.java.
 */
@Component
public class SimulatedLatency {

    @ConfigurationProperties("shop.latency")
    public record Settings(int listMs, int productMs, int searchMs,
                           int cartMs, int orderMs, int stockLockMs) {}

    private final Settings settings;

    public SimulatedLatency(Settings settings) {
        this.settings = settings;
    }

    public Settings settings() {
        return settings;
    }

    public void hold(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted during simulated query", e);
        }
    }
}
