package com.argus.rag.common.config;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.jsontype.impl.LaissezFaireSubTypeValidator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;

/**
 * 缓存配置：用 Redis 作为 Spring Cache 的后端实现。
 * <p>
 * 统一 30 分钟过期，key 用 String 序列化、value 用 JSON 序列化。
 * 业务代码通过 {@code @Cacheable} 使用缓存，底层实现可切换（Redis / 本地 Caffeine）而不改业务代码。
 * </p>
 */
@Configuration
public class CacheConfig {

    @Bean
    @SuppressWarnings("deprecation") // DefaultTyping.EVERYTHING 已废弃，但 record（final 类）需要它才能写入 @class
    public RedisCacheManager cacheManager(RedisConnectionFactory connectionFactory) {
        /*
        默认 GenericJackson2JsonRedisSerializer 用 NON_FINAL 类型提示，但 record（如 QueryPlanResult）
        是 final 类，不会写入 @class 类型信息，反序列化时会退化成 LinkedHashMap 导致类型错误。
        这里改用 EVERYTHING，让 String 和 record 都能正确往返。
         */
        ObjectMapper objectMapper = new ObjectMapper();
        objectMapper.activateDefaultTyping(
                LaissezFaireSubTypeValidator.instance,
                ObjectMapper.DefaultTyping.EVERYTHING,
                JsonTypeInfo.As.PROPERTY);

        RedisCacheConfiguration config = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofMinutes(30))
                .serializeKeysWith(RedisSerializationContext.SerializationPair
                        .fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair
                        .fromSerializer(new GenericJackson2JsonRedisSerializer(objectMapper)));

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(config)
                .build();
    }
}
