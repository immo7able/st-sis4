package kz.kbtu.sis4.shop;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * SIS 4 load-test target: a small shop API.
 *
 * <pre>
 *   client ─► Tomcat (200 threads)
 *               ├─ GET /products/{id} ─► Caffeine cache (500) ─ hit: no DB
 *               └─ everything else ───► HikariCP (6 connections, 1 s timeout → 503)
 *                                         └─ H2 in memory, 5,000 products
 *                                            checkout also takes a JVM-wide inventory lock
 * </pre>
 */
@SpringBootApplication
@EnableCaching
@EnableScheduling
@ConfigurationPropertiesScan
public class ShopApplication {
    public static void main(String[] args) {
        SpringApplication.run(ShopApplication.class, args);
    }
}
