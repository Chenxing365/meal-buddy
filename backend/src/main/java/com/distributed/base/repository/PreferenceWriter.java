package com.distributed.base.repository;

import com.distributed.base.dto.UserPreferenceDto;
import com.distributed.base.entity.UserPreference;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class PreferenceWriter {
    private final MongoTemplate mongo;

    public UserPreference update(String userId, UserPreferenceDto changes) {
        Update update = new Update().setOnInsert("userId", userId).set("updatedAt", LocalDateTime.now());
        if (StringUtils.hasText(changes.getRecommendMode())) {
            update.set("recommendMode", changes.getRecommendMode());
        } else {
            update.setOnInsert("recommendMode", "normal");
        }
        if (changes.getCalorieLimit() != null) {
            update.set("calorieLimit", changes.getCalorieLimit());
        } else {
            update.setOnInsert("calorieLimit", 800);
        }
        if (changes.getFlavorTags() != null) {
            update.set("flavorTags", changes.getFlavorTags());
        } else {
            update.setOnInsert("flavorTags", List.of());
        }
        if (changes.getAllergyTags() != null) {
            update.set("allergyTags", changes.getAllergyTags());
        } else {
            update.setOnInsert("allergyTags", List.of());
        }
        return mongo.findAndModify(Query.query(Criteria.where("userId").is(userId)), update,
                FindAndModifyOptions.options().upsert(true).returnNew(true), UserPreference.class);
    }
}
