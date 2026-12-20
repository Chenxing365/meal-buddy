package com.distributed.base.repository;

import com.distributed.base.entity.Order;
import com.distributed.base.entity.OrderItem;
import com.distributed.base.entity.VerifyRecord;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class OrderRepository {
    private static final RowMapper<Order> ORDER = (rs, row) -> Order.builder()
            .id(rs.getString("id")).orderNo(rs.getString("order_no"))
            .userId(rs.getString("user_id")).merchantId(rs.getString("merchant_id"))
            .fulfillType(rs.getInt("fulfill_type")).totalAmount(rs.getBigDecimal("total_amount").doubleValue())
            .status(rs.getInt("status")).address(rs.getString("address")).pickupCode(rs.getString("pickup_code"))
            .paymentTime(rs.getObject("payment_time", LocalDateTime.class))
            .createdAt(rs.getObject("created_at", LocalDateTime.class))
            .updatedAt(rs.getObject("updated_at", LocalDateTime.class)).build();

    private static final String DELIVERY_TASKS = """
            SELECT task.order_id, task.delivery_status, o.address
            FROM delivery_sync_tasks task JOIN orders o ON o.id = task.order_id
            """;
    private static final RowMapper<DeliveryTask> DELIVERY_TASK = (rs, row) -> new DeliveryTask(
            rs.getString("order_id"), rs.getInt("delivery_status"), rs.getString("address"));

    private final HikariDataSource dataSource;
    private final JdbcTemplate sql;
    private final NamedParameterJdbcTemplate namedSql;
    private final TransactionTemplate transaction;

    public OrderRepository(@Value("${meal-buddy.trade.jdbc-url}") String url,
                           @Value("${meal-buddy.trade.username}") String username,
                           @Value("${meal-buddy.trade.password}") String password) {
        dataSource = new HikariDataSource();
        dataSource.setPoolName("meal-buddy-trade");
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(username);
        dataSource.setPassword(password);
        dataSource.setMaximumPoolSize(10);
        dataSource.setConnectionTimeout(3000);
        dataSource.setInitializationFailTimeout(-1);
        sql = new JdbcTemplate(dataSource);
        namedSql = new NamedParameterJdbcTemplate(sql);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @PreDestroy
    public void close() {
        dataSource.close();
    }

    public Order save(Order order) {
        LocalDateTime now = LocalDateTime.now();
        order.setId(UUID.randomUUID().toString());
        order.setCreatedAt(now);
        order.setUpdatedAt(now);
        transaction.executeWithoutResult(status -> insert(order));
        return order;
    }

    public void importLegacy(Order order, VerifyRecord verification) {
        transaction.executeWithoutResult(status -> {
            if (sql.queryForObject("SELECT COUNT(*) FROM orders WHERE id = ?", Long.class, order.getId()) > 0) {
                return;
            }
            if (verification != null) {
                order.setStatus(3);
            }
            insert(order);
            if (verification != null) {
                insertVerification(verification);
            }
        });
    }

    private void insert(Order order) {
        sql.update("""
                INSERT INTO orders (id, order_no, user_id, merchant_id, fulfill_type, total_amount,
                    status, address, pickup_code, payment_time, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, order.getId(), order.getOrderNo(), order.getUserId(), order.getMerchantId(),
                order.getFulfillType(), money(order.getTotalAmount()), order.getStatus(), order.getAddress(),
                order.getPickupCode(), order.getPaymentTime(), order.getCreatedAt(), order.getUpdatedAt());
        List<OrderItem> items = order.getItems();
        for (int i = 0; i < items.size(); i++) {
            OrderItem item = items.get(i);
            sql.update("""
                    INSERT INTO order_items (order_id, line_no, dish_id, dish_name, unit_price, quantity)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, order.getId(), i, item.getDishId(), item.getName(), money(item.getPrice()), item.getQuantity());
        }
        if (order.getFulfillType() == 0 && order.getStatus() < 5) {
            queueDelivery(order.getId(), order.getStatus() == 0 ? 0 : 1);
        }
    }

    private void queueDelivery(String orderId, int deliveryStatus) {
        sql.update("""
                INSERT INTO delivery_sync_tasks (order_id, delivery_status, next_attempt_at)
                VALUES (?, ?, CURRENT_TIMESTAMP(6)) AS incoming
                ON DUPLICATE KEY UPDATE delivery_status = incoming.delivery_status,
                    next_attempt_at = incoming.next_attempt_at
                """, orderId, deliveryStatus);
    }

    public Optional<DeliveryTask> findDeliveryTask(String orderId) {
        return sql.query(DELIVERY_TASKS + " WHERE task.order_id = ?", DELIVERY_TASK, orderId).stream().findFirst();
    }

    public List<DeliveryTask> findDueDeliveryTasks(int limit) {
        return sql.query(DELIVERY_TASKS + """
                 WHERE task.next_attempt_at <= CURRENT_TIMESTAMP(6)
                 ORDER BY task.next_attempt_at, task.order_id LIMIT ?
                """, DELIVERY_TASK, limit);
    }

    public void completeDeliveryTask(DeliveryTask task) {
        sql.update("DELETE FROM delivery_sync_tasks WHERE order_id = ? AND delivery_status = ?",
                task.orderId(), task.deliveryStatus());
    }

    public void deferDeliveryTask(DeliveryTask task) {
        sql.update("""
                UPDATE delivery_sync_tasks SET next_attempt_at = CURRENT_TIMESTAMP(6) + INTERVAL 30 SECOND
                WHERE order_id = ? AND delivery_status = ?
                """, task.orderId(), task.deliveryStatus());
    }

    public record DeliveryTask(String orderId, int deliveryStatus, String address) {}

    public boolean pay(Order order, LocalDateTime paidAt) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            int updated = sql.update("""
                    UPDATE orders SET status = 1, payment_time = ?, updated_at = ?
                    WHERE id = ? AND user_id = ? AND status = 0
                    """, paidAt, paidAt, order.getId(), order.getUserId());
            if (updated == 0) {
                return false;
            }
            sql.update("""
                    INSERT INTO payments (order_id, amount, method, paid_at)
                    SELECT id, total_amount, 'SIMULATED', payment_time FROM orders WHERE id = ?
                    """, order.getId());
            if (order.getFulfillType() == 0) {
                queueDelivery(order.getId(), 1);
            }
            return true;
        }));
    }

    public boolean verify(VerifyRecord record) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            int updated = sql.update("""
                    UPDATE orders SET status = 3, updated_at = ?
                    WHERE id = ? AND merchant_id = ? AND status = 1 AND fulfill_type IN (1, 2)
                    """, record.getVerifiedAt(), record.getOrderId(), record.getMerchantId());
            if (updated == 0) {
                return false;
            }
            insertVerification(record);
            return true;
        }));
    }

    private void insertVerification(VerifyRecord record) {
        sql.update("""
                INSERT INTO order_verifications (order_id, merchant_id, operator_name, verify_type, verified_at)
                VALUES (?, ?, ?, ?, ?)
                """, record.getOrderId(), record.getMerchantId(), record.getOperator(),
                record.getVerifyType(), record.getVerifiedAt());
    }

    public Optional<Order> findById(String id) {
        return withItems(sql.query("SELECT * FROM orders WHERE id = ?", ORDER, id)).stream().findFirst();
    }

    public Optional<Order> findByPickupCodeAndMerchantId(String pickupCode, String merchantId) {
        return sql.query("""
                SELECT * FROM orders WHERE merchant_id = ? AND pickup_code = ?
                ORDER BY (status = 1) DESC, created_at DESC, id DESC LIMIT 1
                """, ORDER, merchantId, pickupCode).stream().findFirst();
    }

    public Page<Order> findByUserIdOrderByCreatedAtDesc(String userId, Pageable page) {
        long total = sql.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id = ?", Long.class, userId);
        List<Order> rows = sql.query("""
                SELECT * FROM orders WHERE user_id = ? ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?
                """, ORDER, userId, page.getPageSize(), page.getOffset());
        return new PageImpl<>(withItems(rows), page, total);
    }

    public Page<Order> findByMerchantIdOrderByCreatedAtDesc(String merchantId, Pageable page) {
        long total = countByMerchantId(merchantId);
        List<Order> rows = sql.query("""
                SELECT * FROM orders WHERE merchant_id = ? ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?
                """, ORDER, merchantId, page.getPageSize(), page.getOffset());
        return new PageImpl<>(withItems(rows), page, total);
    }

    public List<Order> findByMerchantIdAndCreatedAtBetween(String merchantId, LocalDateTime start, LocalDateTime end) {
        return sql.query("SELECT * FROM orders WHERE merchant_id = ? AND created_at BETWEEN ? AND ?",
                ORDER, merchantId, start, end);
    }

    public long countVerifications(String merchantId, LocalDateTime start, LocalDateTime end) {
        return sql.queryForObject("""
                SELECT COUNT(*) FROM order_verifications WHERE merchant_id = ? AND verified_at BETWEEN ? AND ?
                """, Long.class, merchantId, start, end);
    }

    public long countByMerchantId(String merchantId) {
        return sql.queryForObject("SELECT COUNT(*) FROM orders WHERE merchant_id = ?", Long.class, merchantId);
    }

    private List<Order> withItems(List<Order> orders) {
        if (orders.isEmpty()) {
            return orders;
        }
        Map<String, Order> index = new HashMap<>();
        orders.forEach(order -> index.put(order.getId(), order));
        namedSql.query("""
                SELECT order_id, dish_id, dish_name, unit_price, quantity FROM order_items
                WHERE order_id IN (:ids) ORDER BY order_id, line_no
                """, Map.of("ids", index.keySet()), rs -> {
            index.get(rs.getString("order_id")).getItems().add(OrderItem.builder()
                    .dishId(rs.getString("dish_id")).name(rs.getString("dish_name"))
                    .price(rs.getBigDecimal("unit_price").doubleValue()).quantity(rs.getInt("quantity")).build());
        });
        return orders;
    }

    private static BigDecimal money(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }
}
