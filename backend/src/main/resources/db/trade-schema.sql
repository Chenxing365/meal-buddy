CREATE TABLE IF NOT EXISTS orders (
    id VARCHAR(64) PRIMARY KEY,
    order_no VARCHAR(64) NOT NULL UNIQUE,
    user_id VARCHAR(64) NOT NULL,
    merchant_id VARCHAR(64) NOT NULL,
    fulfill_type TINYINT NOT NULL,
    total_amount DECIMAL(14,2) NOT NULL CHECK (total_amount >= 0),
    status TINYINT NOT NULL CHECK (status BETWEEN 0 AND 5),
    address TEXT,
    pickup_code CHAR(6),
    active_pickup_code CHAR(6) GENERATED ALWAYS AS
        (CASE WHEN status IN (0, 1) THEN pickup_code ELSE NULL END) STORED,
    payment_time DATETIME(6),
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    KEY orders_user_date (user_id, created_at, id),
    KEY orders_merchant_date (merchant_id, created_at, id),
    UNIQUE KEY orders_active_pickup (merchant_id, active_pickup_code),
    KEY orders_pickup (merchant_id, pickup_code, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS delivery_sync_tasks (
    order_id VARCHAR(64) PRIMARY KEY,
    delivery_status TINYINT NOT NULL CHECK (delivery_status IN (0, 1)),
    next_attempt_at DATETIME(6) NOT NULL,
    KEY delivery_sync_due (next_attempt_at, order_id),
    FOREIGN KEY (order_id) REFERENCES orders (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS order_items (
    order_id VARCHAR(64) NOT NULL,
    line_no INT NOT NULL,
    dish_id VARCHAR(64) NOT NULL,
    dish_name VARCHAR(255) NOT NULL,
    unit_price DECIMAL(14,2) NOT NULL CHECK (unit_price >= 0),
    quantity INT NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (order_id, line_no),
    FOREIGN KEY (order_id) REFERENCES orders (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS payments (
    order_id VARCHAR(64) PRIMARY KEY,
    amount DECIMAL(14,2) NOT NULL CHECK (amount >= 0),
    method VARCHAR(24) NOT NULL,
    paid_at DATETIME(6) NOT NULL,
    FOREIGN KEY (order_id) REFERENCES orders (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE IF NOT EXISTS order_verifications (
    order_id VARCHAR(64) PRIMARY KEY,
    merchant_id VARCHAR(64) NOT NULL,
    operator_name VARCHAR(255),
    verify_type TINYINT NOT NULL,
    verified_at DATETIME(6) NOT NULL,
    KEY verifications_merchant_date (merchant_id, verified_at),
    FOREIGN KEY (order_id) REFERENCES orders (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
