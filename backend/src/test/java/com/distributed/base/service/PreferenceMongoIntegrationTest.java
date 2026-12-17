package com.distributed.base.service;

import com.distributed.base.dto.UserPreferenceDto;
import com.distributed.base.entity.UserPreference;
import com.distributed.base.repository.FavoriteRepository;
import com.distributed.base.repository.PreferenceWriter;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "TEST_BUSINESS_MONGO_URI", matches = ".+")
class PreferenceMongoIntegrationTest {
    @Test
    @SuppressWarnings("unchecked")
    void persistsFavoriteChangesAndPreservesFieldsWhenChangingMode() {
        try (var client = MongoClients.create(System.getenv("TEST_BUSINESS_MONGO_URI"))) {
            var mongo = new MongoTemplate(client, "mealbuddy_it_" + UUID.randomUUID().toString().replace("-", ""));
            var writer = new PreferenceWriter(mongo);
            UserPreference initial = writer.update("buyer", UserPreferenceDto.builder().allergyTags(List.of("花生")).build());
            assertEquals("normal", initial.getRecommendMode());
            UserPreference modified = writer.update("buyer", UserPreferenceDto.builder().recommendMode("slim").build());
            assertEquals(initial.getId(), modified.getId());
            assertEquals(List.of("花生"), modified.getAllergyTags());
            assertEquals("slim", modified.getRecommendMode());

            RedisTemplate<String, Object> redis = mock(RedisTemplate.class);
            SetOperations<String, Object> legacy = mock(SetOperations.class);
            when(redis.opsForSet()).thenReturn(legacy);
            when(legacy.members("user:favorites:buyer:dish")).thenReturn(Set.of("legacy-dish"));
            var favorites = new FavoriteRepository(mongo, redis);
            ReflectionTestUtils.setField(favorites, "importLegacyRedis", true);
            assertEquals(Set.of("legacy-dish"), favorites.find("buyer", "dish"));
            assertFalse(favorites.toggle("buyer", "dish", "legacy-dish"));
            assertTrue(favorites.toggle("buyer", "dish", "$dish"));
            assertEquals(Set.of("$dish"), favorites.find("buyer", "dish"));
            verify(legacy, times(1)).members("user:favorites:buyer:dish");
        }
    }
}
