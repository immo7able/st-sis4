package kz.kbtu.sis4.shop;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/** Write side: carts and orders. Each public method is one transaction = one connection. */
@Service
public class OrderService {

    public static class EmptyCartException extends RuntimeException {}
    public static class UnknownProductException extends RuntimeException {}

    public record CartSummary(int items) {}
    public record Order(long orderId, int lines, BigDecimal total) {}

    private final JdbcTemplate jdbc;
    private final SimulatedLatency latency;
    /** Stock updates are serialised, like SELECT ... FOR UPDATE on a hot inventory row. */
    private final ReentrantLock inventoryLock = new ReentrantLock(true);
    private final AtomicLong lockWaitNanos = new AtomicLong();
    private final AtomicLong orders = new AtomicLong();

    public OrderService(JdbcTemplate jdbc, SimulatedLatency latency) {
        this.jdbc = jdbc;
        this.latency = latency;
    }

    @Transactional
    public CartSummary addToCart(String userId, int productId, int quantity) {
        latency.hold(latency.settings().cartMs());
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM product WHERE id = ?", Integer.class, productId);
        if (exists == null || exists == 0) throw new UnknownProductException();
        jdbc.update("""
                MERGE INTO cart_item c
                USING (VALUES (CAST(? AS VARCHAR(64)), CAST(? AS INT), CAST(? AS INT))) AS v(u, p, q)
                ON c.user_id = v.u AND c.product_id = v.p
                WHEN MATCHED THEN UPDATE SET c.quantity = c.quantity + v.q
                WHEN NOT MATCHED THEN INSERT (user_id, product_id, quantity) VALUES (v.u, v.p, v.q)
                """, userId, productId, quantity);
        Integer items = jdbc.queryForObject("SELECT COUNT(*) FROM cart_item WHERE user_id = ?", Integer.class, userId);
        return new CartSummary(items == null ? 0 : items);
    }

    @Transactional
    public Order checkout(String userId) {
        List<Map<String, Object>> lines = jdbc.queryForList("""
                SELECT c.product_id, c.quantity, p.price
                FROM cart_item c JOIN product p ON p.id = c.product_id
                WHERE c.user_id = ?""", userId);
        if (lines.isEmpty()) throw new EmptyCartException();

        latency.hold(latency.settings().orderMs());          // validate, price, write the order
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> l : lines) {
            total = total.add(((BigDecimal) l.get("PRICE")).multiply(BigDecimal.valueOf((Integer) l.get("QUANTITY"))));
        }
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        BigDecimal orderTotal = total;
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO orders (user_id, total) VALUES (?, ?)", new String[]{"ID"});
            ps.setString(1, userId);
            ps.setBigDecimal(2, orderTotal);
            return ps;
        }, key);
        long orderId = key.getKey().longValue();

        long t0 = System.nanoTime();
        inventoryLock.lock();
        lockWaitNanos.addAndGet(System.nanoTime() - t0);
        try {
            latency.hold(latency.settings().stockLockMs());
            for (Map<String, Object> l : lines) {
                jdbc.update("INSERT INTO order_line (order_id, product_id, quantity, price) VALUES (?, ?, ?, ?)",
                        orderId, l.get("PRODUCT_ID"), l.get("QUANTITY"), l.get("PRICE"));
                jdbc.update("UPDATE product SET stock = stock - ? WHERE id = ?", l.get("QUANTITY"), l.get("PRODUCT_ID"));
            }
        } finally {
            inventoryLock.unlock();
        }
        jdbc.update("DELETE FROM cart_item WHERE user_id = ?", userId);
        orders.incrementAndGet();
        return new Order(orderId, lines.size(), total);
    }

    public long orders() { return orders.get(); }
    public double lockWaitMs() { return lockWaitNanos.get() / 1e6; }
}
