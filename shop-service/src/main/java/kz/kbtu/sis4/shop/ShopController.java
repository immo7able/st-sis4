package kz.kbtu.sis4.shop;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class ShopController {

    public record AddToCartRequest(int productId, Integer quantity) {}

    private final CatalogRepository catalog;
    private final ProductCache productCache;
    private final OrderService orders;

    public ShopController(CatalogRepository catalog, ProductCache productCache, OrderService orders) {
        this.catalog = catalog;
        this.productCache = productCache;
        this.orders = orders;
    }

    /** 20 ms-class query: one page of the catalogue, optionally filtered by category. */
    @GetMapping("/products")
    public CatalogRepository.Page products(@RequestParam(defaultValue = "1") int page,
                                           @RequestParam(required = false) String category) {
        return catalog.page(Math.max(1, page), category);
    }

    /** Cached: a hit never touches the DB pool. */
    @GetMapping("/products/{id}")
    public ResponseEntity<?> product(@PathVariable int id) {
        CatalogRepository.Product p = productCache.get(id);
        return p == null
                ? ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "product not found"))
                : ResponseEntity.ok(p);
    }

    /** Deliberately slow. */
    @GetMapping("/search")
    public CatalogRepository.SearchResult search(@RequestParam(defaultValue = "") String q) {
        return catalog.search(q);
    }

    @PostMapping("/cart")
    public OrderService.CartSummary addToCart(@RequestHeader("X-User-Id") String userId,
                                              @RequestBody AddToCartRequest req) {
        int qty = req.quantity() == null ? 1 : Math.max(1, req.quantity());
        return orders.addToCart(userId, req.productId(), qty);
    }

    @PostMapping("/orders")
    public OrderService.Order checkout(@RequestHeader("X-User-Id") String userId) {
        return orders.checkout(userId);
    }
}
