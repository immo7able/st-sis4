# Single-user baseline (tools/baseline.py)

60 sequential requests per row, after 600 warm-up requests. Times in ms, measured by the client.

| Request | p50 | p95 | mean |
|---|---|---|---|
| GET /products | 45.7 | 46.8 | 40.3 |
| GET /products?category | 32.2 | 46.9 | 38.2 |
| GET /products/[id] (hit) | 0.8 | 1.0 | 0.8 |
| GET /products/[id] (miss) | 30.8 | 31.9 | 27.2 |
| GET /search | 124.5 | 135.7 | 125.3 |
| POST /cart | 45.7 | 47.6 | 40.7 |
| POST /orders (after cart) | 61.4 | 76.7 | 57.9 |
