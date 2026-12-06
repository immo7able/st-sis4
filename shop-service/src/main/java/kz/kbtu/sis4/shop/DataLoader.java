package kz.kbtu.sis4.shop;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Fills the product table with the same 5,000 products on every start (fixed seed). */
@Component
public class DataLoader implements ApplicationRunner {

    static final String[] CATEGORIES = {"hammers", "saws", "drills", "pliers", "wrenches",
                                        "screwdrivers", "sanders", "clamps"};
    private static final Logger log = LoggerFactory.getLogger(DataLoader.class);

    private final JdbcTemplate jdbc;
    private final int productCount;

    public DataLoader(JdbcTemplate jdbc, @Value("${shop.products}") int productCount) {
        this.jdbc = jdbc;
        this.productCount = productCount;
    }

    @Override
    public void run(ApplicationArguments args) {
        Random rnd = new Random(42);
        List<Object[]> rows = new ArrayList<>(productCount);
        for (int id = 1; id <= productCount; id++) {
            String category = CATEGORIES[rnd.nextInt(CATEGORIES.length)];
            String singular = category.substring(0, 1).toUpperCase() + category.substring(1, category.length() - 1);
            BigDecimal price = BigDecimal.valueOf(500 + rnd.nextInt(49500), 2);
            rows.add(new Object[]{id, singular + " model " + id, category, price, 1_000_000});
        }
        jdbc.batchUpdate("INSERT INTO product (id, name, category, price, stock) VALUES (?, ?, ?, ?, ?)", rows);
        log.info("loaded {} products", productCount);
    }
}
