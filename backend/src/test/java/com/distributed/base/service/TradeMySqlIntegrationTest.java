package com.distributed.base.service;

import com.distributed.base.entity.Order;
import com.distributed.base.entity.OrderItem;
import com.distributed.base.entity.VerifyRecord;
import com.distributed.base.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.DriverManager;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "TEST_TRADE_JDBC_URL", matches = ".+")
class TradeMySqlIntegrationTest {
    @Test
    void commitsOnlyOnePaymentAndOneVerificationForAnOrder() throws Exception {
        String url = System.getenv("TEST_TRADE_JDBC_URL");
        String user = System.getenv().getOrDefault("TEST_TRADE_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_TRADE_PASSWORD", "");
        var workers = Executors.newFixedThreadPool(2);
        try {
            var orders = new OrderRepository(url, user, password);
            try {
                Order order = orders.save(Order.builder().orderNo(UUID.randomUUID().toString())
                        .userId("integration-buyer").merchantId("integration-shop")
                        .totalAmount(12.30).fulfillType(1).pickupCode("412753")
                        .items(List.of(OrderItem.builder().dishId("test-dish").name("合成菜品")
                                .price(6.15).quantity(2).build())).build());
                LocalDateTime now = LocalDateTime.now();
                var first = workers.submit(() -> orders.pay(order, now));
                var second = workers.submit(() -> orders.pay(order, now));
                assertNotEquals(first.get(), second.get());
                assertEquals(1, orders.findById(order.getId()).orElseThrow().getStatus());
                assertEquals(2, orders.findById(order.getId()).orElseThrow().getItems().get(0).getQuantity());

                VerifyRecord record = VerifyRecord.builder().orderId(order.getId())
                        .merchantId(order.getMerchantId()).operator("integration operator").verifiedAt(now).build();
                assertTrue(orders.verify(record));
                assertFalse(orders.verify(record));
                assertEquals(3, orders.findById(order.getId()).orElseThrow().getStatus());

                try (var connection = DriverManager.getConnection(url, user, password);
                     var paymentQuery = connection.prepareStatement("SELECT amount FROM payments WHERE order_id = ?")) {
                    paymentQuery.setString(1, order.getId());
                    try (var rows = paymentQuery.executeQuery()) {
                        assertTrue(rows.next());
                        assertEquals("12.30", rows.getBigDecimal(1).toPlainString());
                        assertFalse(rows.next());
                    }
                }
            } finally {
                orders.close();
            }
        } finally {
            workers.shutdownNow();
        }
    }
}
