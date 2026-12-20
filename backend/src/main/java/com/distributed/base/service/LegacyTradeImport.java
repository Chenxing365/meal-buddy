package com.distributed.base.service;

import com.distributed.base.entity.Order;
import com.distributed.base.entity.VerifyRecord;
import com.distributed.base.repository.OrderRepository;
import org.springframework.data.mongodb.core.query.Criteria;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.util.stream.Stream;

/** Run with transaction writes paused during cutover. Historical paid orders do not create payment receipts. */
@Slf4j
@Component
@Profile("migrate-legacy-orders")
@RequiredArgsConstructor
public class LegacyTradeImport implements ApplicationRunner {
    private final MongoTemplate mongo;
    private final OrderRepository orders;

    @Override
    public void run(ApplicationArguments args) {
        long imported;
        try (Stream<Order> source = mongo.stream(new Query().cursorBatchSize(200), Order.class)) {
            imported = source.mapToLong(order -> {
                VerifyRecord verification = mongo.findOne(Query.query(Criteria.where("orderId").is(order.getId())),
                        VerifyRecord.class);
                orders.importLegacy(order, verification);
                return 1;
            }).sum();
        }
        log.info("历史订单导入核对完成，共处理 {} 笔源订单", imported);
    }
}
