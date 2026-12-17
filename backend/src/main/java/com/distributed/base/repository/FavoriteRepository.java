package com.distributed.base.repository;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.UpdateOptions;
import lombok.RequiredArgsConstructor;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

@Repository
@RequiredArgsConstructor
public class FavoriteRepository {
    private static final String COLLECTION = "user_favorites";

    private final MongoTemplate mongo;
    private final RedisTemplate<String, Object> redis;

    @Value("${meal-buddy.favorites.import-legacy-redis}")
    private boolean importLegacyRedis;

    public boolean toggle(String userId, String type, String targetId) {
        MongoCollection<Document> collection = mongo.getCollection(COLLECTION);
        Document query = key(userId, type);
        ensureInitialized(collection, query, userId, type);

        Document target = new Document("$literal", targetId);
        Document targetList = new Document("$literal", List.of(targetId));
        Document next = new Document("$cond", List.of(
                new Document("$in", List.of(target, "$targets")),
                new Document("$setDifference", List.of("$targets", targetList)),
                new Document("$concatArrays", List.of("$targets", targetList))));
        Document updated = collection.findOneAndUpdate(query, List.of(new Document("$set", new Document("targets", next))),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        return updated.getList("targets", String.class).contains(targetId);
    }

    public Set<String> find(String userId, String type) {
        MongoCollection<Document> collection = mongo.getCollection(COLLECTION);
        Document query = key(userId, type);
        ensureInitialized(collection, query, userId, type);
        List<String> values = collection.find(query).first().getList("targets", String.class);
        return new LinkedHashSet<>(values);
    }

    private void ensureInitialized(MongoCollection<Document> collection, Document query, String userId, String type) {
        if (collection.find(query).projection(new Document("_id", 1)).first() != null) {
            return;
        }
        List<String> initial = List.of();
        if (importLegacyRedis) {
            Set<Object> legacy = redis.opsForSet().members("user:favorites:" + userId + ":" + type);
            if (legacy != null) {
                initial = legacy.stream().filter(Objects::nonNull).map(Object::toString).sorted().toList();
            }
        }
        collection.updateOne(query, new Document("$setOnInsert", new Document("targets", initial)),
                new UpdateOptions().upsert(true));
    }

    private Document key(String userId, String type) {
        return new Document("_id", new Document("user_id", userId).append("type", type));
    }
}
