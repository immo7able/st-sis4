"""
locustfile.py - SIS 4 workload model for shop-service (Spring Boot).

Interactive:
    python -m locust -f locustfile.py --host http://127.0.0.1:8000
    then open http://localhost:8089

Headless, all load levels:  see run_tests.ps1

Workload model (ASSUMED - there are no analytics for a practice server).
One "task" is one user action, followed by think time:

    45%  browse      GET /products?page=N   (30% of these also filter by category)
    30%  view item   GET /products/{id}     80% of views go to the 100 most popular
                                            products, 20% to the other 4,900
    10%  search      GET /search?q=...      the deliberately slow endpoint
    10%  add to cart POST /cart
     5%  buy now     POST /cart, then POST /orders   (two requests, no pause between)

So 100 tasks send 105 requests. Think time: uniform 0.5 - 1.5 s, mean 1.0 s.
"""
import random
import uuid

from locust import HttpUser, between, task

CATEGORIES = ["hammers", "saws", "drills", "pliers", "wrenches", "screwdrivers", "sanders", "clamps"]
SEARCH_TERMS = ["drill", "saw", "hammer", "model 12", "pliers", "clamp", "model 7"]
PRODUCTS = 5000
POPULAR = 100          # the "front page" products


def product_id():
    """80/20 popularity: most views go to a small set of popular products."""
    if random.random() < 0.8:
        return random.randint(1, POPULAR)
    return random.randint(POPULAR + 1, PRODUCTS)


class ShopUser(HttpUser):
    wait_time = between(0.5, 1.5)

    def on_start(self):
        self.client.headers["X-User-Id"] = str(uuid.uuid4())

    @task(45)
    def browse(self):
        params = {"page": random.randint(1, 250)}
        if random.random() < 0.3:
            params["category"] = random.choice(CATEGORIES)
        self.client.get("/products", params=params, name="GET /products")

    @task(30)
    def view_item(self):
        self.client.get(f"/products/{product_id()}", name="GET /products/[id]")

    @task(10)
    def search(self):
        self.client.get("/search", params={"q": random.choice(SEARCH_TERMS)}, name="GET /search")

    @task(10)
    def add_to_cart(self):
        self.client.post("/cart", json={"productId": random.randint(1, PRODUCTS),
                                        "quantity": random.randint(1, 3)}, name="POST /cart")

    @task(5)
    def buy_now(self):
        r = self.client.post("/cart", json={"productId": product_id(), "quantity": 1},
                             name="POST /cart")
        if r.ok:   # no point checking out if the item never reached the cart
            self.client.post("/orders", name="POST /orders")
