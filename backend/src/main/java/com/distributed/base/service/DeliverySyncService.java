package com.distributed.base.service;

import com.distributed.base.entity.DeliveryRecord;
import com.distributed.base.repository.OrderRepository;
import com.distributed.base.repository.OrderRepository.DeliveryTask;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Slf4j
@Service
@RequiredArgsConstructor
public class DeliverySyncService {
    private final OrderRepository orders;
    private final MongoTemplate mongo;

    /** Called after the transaction. The durable task remains available if any step fails. */
    public void sync(String orderId) {
        try {
            orders.findDeliveryTask(orderId).ifPresent(this::deliver);
        } catch (RuntimeException e) {
            log.warn("配送同步稍后由后台重试: orderId={}", orderId, e);
        }
    }

    @Scheduled(fixedDelayString = "${meal-buddy.trade.delivery-poll-ms:5000}", initialDelay = 5000)
    public void retryPending() {
        orders.findDueDeliveryTasks(50).forEach(this::deliver);
    }

    private void deliver(DeliveryTask task) {
        try {
            writeDelivery(task);
            orders.completeDeliveryTask(task);
        } catch (RuntimeException e) {
            log.warn("配送同步失败，将自动重试: orderId={}", task.orderId(), e);
            try {
                orders.deferDeliveryTask(task);
            } catch (RuntimeException deferFailure) {
                log.warn("未能延迟配送任务，任务仍可重试: orderId={}", task.orderId(), deferFailure);
            }
        }
    }

    private void writeDelivery(DeliveryTask task) {
        LocalDateTime now = LocalDateTime.now();
        Query query = Query.query(Criteria.where("orderId").is(task.orderId()));
        Update update = new Update()
                .setOnInsert("address", task.address())
                .setOnInsert("createdAt", now)
                .max("deliveryStatus", task.deliveryStatus())
                .set("updatedAt", now);
        try {
            mongo.upsert(query, update, DeliveryRecord.class);
        } catch (DuplicateKeyException e) {
            // A concurrent consumer may have inserted the same order's document.
            mongo.upsert(query, update, DeliveryRecord.class);
        }
    }
}
