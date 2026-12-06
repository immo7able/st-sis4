CREATE TABLE product (
    id       INT PRIMARY KEY,
    name     VARCHAR(100)  NOT NULL,
    category VARCHAR(30)   NOT NULL,
    price    DECIMAL(10,2) NOT NULL,
    stock    INT           NOT NULL
);
CREATE INDEX idx_product_category ON product(category);

CREATE TABLE cart_item (
    user_id    VARCHAR(64) NOT NULL,
    product_id INT         NOT NULL REFERENCES product(id),
    quantity   INT         NOT NULL,
    PRIMARY KEY (user_id, product_id)
);

CREATE TABLE orders (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id    VARCHAR(64)   NOT NULL,
    total      DECIMAL(12,2) NOT NULL,
    created_at TIMESTAMP     DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE order_line (
    order_id   BIGINT NOT NULL REFERENCES orders(id),
    product_id INT    NOT NULL REFERENCES product(id),
    quantity   INT    NOT NULL,
    price      DECIMAL(10,2) NOT NULL
);
