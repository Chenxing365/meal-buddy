package com.distributed.base.service;

import com.distributed.base.entity.DeliveryRecord;
import com.distributed.base.entity.Order;
import com.distributed.base.entity.OrderItem;
import com.distributed.base.entity.VerifyRecord;
import com.distributed.base.repository.OrderRepository;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.sql.DriverManager;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "TEST_TRADE_JDBC_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TEST_BUSINESS_MONGO_URI", matches = ".+")
class DeliveryAndMigrationIntegrationTest {
    @Test
    void resumesFailedDeliveryAndImportsHistoricalOrdersIdempotently() throws Exception {
        String url = System.getenv("TEST_TRADE_JDBC_URL");
        String user = System.getenv().getOrDefault("TEST_TRADE_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_TRADE_PASSWORD", "");
        var orders = new OrderRepository(url, user, password);
        try (var mongoClient = MongoClients.create(System.getenv("TEST_BUSINESS_MONGO_URI"));
             var sql = DriverManager.getConnection(url, user, password)) {
            var mongo = new MongoTemplate(mongoClient, "mealbuddy_it_" + UUID.randomUUID().toString().replace("-", ""));
            mongo.indexOps(DeliveryRecord.class).ensureIndex(new Index().on("orderId",
                    org.springframework.data.domain.Sort.Direction.ASC).unique());
            Order delivery = orders.save(Order.builder().orderNo(UUID.randomUUID().toString())
                    .userId("buyer").merchantId("shop").fulfillType(0).address("测试地址").totalAmount(12.30).build());

            var created = orders.findDeliveryTask(delivery.getId()).orElseThrow();
            assertEquals(0, created.deliveryStatus());
            assertTrue(orders.pay(delivery, LocalDateTime.now()));
            orders.completeDeliveryTask(created);
            var paid = orders.findDeliveryTask(delivery.getId()).orElseThrow();
            assertEquals(1, paid.deliveryStatus());

            MongoTemplate unavailable = mock(MongoTemplate.class);
            when(unavailable.upsert(any(Query.class), any(Update.class), eq(DeliveryRecord.class)))
                    .thenThrow(new IllegalStateException("injected Mongo write failure"));
            new DeliverySyncService(orders, unavailable).retryPending();
            assertTrue(orders.findDeliveryTask(delivery.getId()).isPresent());
            assertFalse(orders.findDueDeliveryTasks(50).contains(paid));

            try (var due = sql.prepareStatement("UPDATE delivery_sync_tasks SET next_attempt_at = CURRENT_TIMESTAMP(6) WHERE order_id = ?")) {
                due.setString(1, delivery.getId());
                assertEquals(1, due.executeUpdate());
            }
            var worker = new DeliverySyncService(orders, mongo);
            worker.retryPending();
            worker.retryPending();
            assertTrue(orders.findDeliveryTask(delivery.getId()).isEmpty());
            Query byOrder = Query.query(Criteria.where("orderId").is(delivery.getId()));
            assertEquals(1, mongo.count(byOrder, DeliveryRecord.class));
            DeliveryRecord recovered = mongo.findOne(byOrder, DeliveryRecord.class);
            assertNotNull(recovered);
            assertEquals(1, recovered.getDeliveryStatus());
            assertEquals("测试地址", recovered.getAddress());

            LocalDateTime past = LocalDateTime.now().withNano(0).minusDays(1);
            Order historical = mongo.insert(Order.builder().orderNo(UUID.randomUUID().toString())
                    .userId("legacy-buyer").merchantId("legacy-shop").fulfillType(1)
                    .totalAmount(18.60).status(1).paymentTime(past).createdAt(past).updatedAt(past)
                    .items(List.of(OrderItem.builder().dishId("legacy-dish").name("历史菜品")
                            .price(18.60).quantity(1).build())).build());
            mongo.insert(VerifyRecord.builder().orderId(historical.getId()).merchantId("legacy-shop")
                    .operator("legacy operator").verifiedAt(past).build());
            var migration = new LegacyTradeImport(mongo, orders);
            migration.run(null);
            migration.run(null);
            Order restored = orders.findById(historical.getId()).orElseThrow();
            assertEquals(3, restored.getStatus());
            assertEquals(past, restored.getPaymentTime());
            assertEquals("历史菜品", restored.getItems().get(0).getName());
            assertEquals(1, orders.countVerifications("legacy-shop", past.minusMinutes(1), past.plusMinutes(1)));
            try (var payment = sql.prepareStatement("SELECT COUNT(*) FROM payments WHERE order_id = ?")) {
                payment.setString(1, historical.getId());
                try (var rows = payment.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals(0, rows.getInt(1));
                }
            }
            assertEquals(1, mongo.findById(historical.getId(), Order.class).getStatus());
        } finally {
            orders.close();
        }
    }
}
