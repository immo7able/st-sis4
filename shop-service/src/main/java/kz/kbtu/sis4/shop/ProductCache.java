package kz.kbtu.sis4.shop;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

/**
 * Cache in front of product lookups. A hit returns without opening a transaction,
 * so it never touches the connection pool. Unknown ids (null) are not cached.
 */
@Service
public class ProductCache {

    private final CatalogRepository catalog;

    public ProductCache(CatalogRepository catalog) {
        this.catalog = catalog;
    }

    @Cacheable(cacheNames = "products", key = "#id", unless = "#result == null")
    public CatalogRepository.Product get(int id) {
        return catalog.findById(id);
    }
}
