package kz.kbtu.sis4.shop;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * Read side of the catalogue. Each method runs in its own transaction, so it holds one
 * Hikari connection from start to finish - including the simulated query time.
 */
@Repository
public class CatalogRepository {

    public record Product(int id, String name, String category, BigDecimal price) {}
    public record Page(int page, int total, List<Product> items) {}
    public record SearchResult(String q, int count, List<Product> items) {}

    static final int PAGE_SIZE = 20;
    private static final RowMapper<Product> ROW = (rs, n) -> new Product(
            rs.getInt("id"), rs.getString("name"), rs.getString("category"), rs.getBigDecimal("price"));

    private final JdbcTemplate jdbc;
    private final SimulatedLatency latency;

    public CatalogRepository(JdbcTemplate jdbc, SimulatedLatency latency) {
        this.jdbc = jdbc;
        this.latency = latency;
    }

    @Transactional(readOnly = true)
    public Page page(int page, String category) {
        latency.hold(latency.settings().listMs());
        int offset = (page - 1) * PAGE_SIZE;
        if (category == null) {
            int total = jdbc.queryForObject("SELECT COUNT(*) FROM product", Integer.class);
            return new Page(page, total, jdbc.query(
                    "SELECT id, name, category, price FROM product ORDER BY id LIMIT ? OFFSET ?",
                    ROW, PAGE_SIZE, offset));
        }
        int total = jdbc.queryForObject("SELECT COUNT(*) FROM product WHERE category = ?", Integer.class, category);
        return new Page(page, total, jdbc.query(
                "SELECT id, name, category, price FROM product WHERE category = ? ORDER BY id LIMIT ? OFFSET ?",
                ROW, category, PAGE_SIZE, offset));
    }

    @Transactional(readOnly = true)
    public Product findById(int id) {
        latency.hold(latency.settings().productMs());
        List<Product> found = jdbc.query("SELECT id, name, category, price FROM product WHERE id = ?", ROW, id);
        return found.isEmpty() ? null : found.get(0);
    }

    /** Deliberately slow: a full scan with LIKE, plus the simulated time. */
    @Transactional(readOnly = true)
    public SearchResult search(String term) {
        latency.hold(latency.settings().searchMs());
        String like = "%" + term.toLowerCase() + "%";
        int count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM product WHERE LOWER(name) LIKE ? OR category LIKE ?", Integer.class, like, like);
        List<Product> items = jdbc.query(
                "SELECT id, name, category, price FROM product WHERE LOWER(name) LIKE ? OR category LIKE ? "
                        + "ORDER BY id LIMIT ?", ROW, like, like, PAGE_SIZE);
        return new SearchResult(term, count, items);
    }
}
