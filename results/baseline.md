# Single-user baseline (tools/baseline.py)

60 sequential requests per row, after 600 warm-up requests. Times in ms, measured by the client.

| Request | p50 | p95 | mean |
|---|---|---|---|
| GET /products | 31.9 | 46.4 | 36.6 |
| GET /products?category | 31.6 | 45.3 | 34.5 |
| GET /products/[id] (hit) | 0.7 | 0.9 | 0.7 |
| GET /products/[id] (miss) | 16.5 | 18.0 | 16.6 |
| GET /search | 124.6 | 137.3 | 125.6 |
| POST /cart | 46.0 | 47.8 | 42.0 |
| POST /orders (after cart) | 61.6 | 77.0 | 57.6 |
