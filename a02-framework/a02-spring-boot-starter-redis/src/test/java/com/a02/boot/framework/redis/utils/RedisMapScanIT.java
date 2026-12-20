package com.a02.boot.framework.redis.utils;

import com.a02.boot.framework.core.utils.SpringUtils;
import com.a02.boot.framework.redis.config.RedisAutoConfiguration;
import com.a02.boot.framework.redis.config.properties.RedissonProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 使用单独的测试进程和本机临时 Redis，默认构建无需启动 Redis。
 * 在项目根目录执行：
 * mvn -pl :a02-spring-boot-starter-redis -am test -Dtest=RedisMapScanIT
 * -Dsurefire.failIfNoSpecifiedTests=false -Da02.redis.testPort=端口
 */
@EnabledIfSystemProperty(named = "a02.redis.testPort", matches = "[0-9]+")
class RedisMapScanIT {
    private static RedissonClient client;

    @BeforeAll
    static void connect() {
        Config config = new Config();
        config.useSingleServer().setAddress("redis://127.0.0.1:" + System.getProperty("a02.redis.testPort"));
        new RedisAutoConfiguration().redissonCustomizer(new RedissonProperties()).customize(config);
        client = Redisson.create(config);
        var factory = new DefaultListableBeanFactory();
        factory.registerSingleton("redissonClient", client);
        new SpringUtils().postProcessBeanFactory(factory);
    }

    @AfterAll
    static void disconnect() {
        if (client != null) {
            client.shutdown();
        }
    }

    @Test
    void visitsFieldValuePairsAcrossBatchesWithoutChangingTheHash() {
        String key = "a02:scan:" + UUID.randomUUID();
        Map<String, String> expected = new HashMap<>();
        for (int i = 0; i < 1024; i++) {
            expected.put("商品:" + i, "描述-" + i);
        }
        try {
            RedisUtils.setCacheMap(key, expected);
            Map<String, String> seen = new HashMap<>();
            RedisUtils.<String>forEachCacheMapEntry(key, 17, seen::put);
            assertEquals(expected, seen);
            assertEquals(expected, RedisUtils.getCacheMap(key));
        } finally {
            RedisUtils.deleteObject(key);
        }
    }

    @Test
    void missingKeyInvokesNoCallback() {
        String key = "a02:scan:" + UUID.randomUUID();
        RedisUtils.forEachCacheMapEntry(key, 8, (field, value) -> fail("unexpected field " + field));
        assertFalse(RedisUtils.isExistsObject(key));
    }

    @Test
    void rejectsInvalidArgumentsEvenForEmptyHashes() {
        String key = "a02:scan:" + UUID.randomUUID();
        for (int count : new int[]{0, -1}) {
            assertThrows(IllegalArgumentException.class,
                    () -> RedisUtils.forEachCacheMapEntry(key, count, (field, value) -> fail()));
        }
        assertThrows(NullPointerException.class, () -> RedisUtils.forEachCacheMapEntry(key, 1, null));
    }

    @Test
    void stopsOnFirstCallbackFailureAndPreservesTheCause() {
        String key = "a02:scan:" + UUID.randomUUID();
        var visits = new AtomicInteger();
        var failure = new IllegalStateException("export interrupted");
        try {
            RedisUtils.setCacheMap(key, Map.of("a", 1, "b", 2));
            var thrown = assertThrows(IllegalStateException.class, () ->
                    RedisUtils.forEachCacheMapEntry(key, 1, (field, value) -> {
                        visits.incrementAndGet();
                        throw failure;
                    }));
            assertSame(failure, thrown);
            assertEquals(1, visits.get());
        } finally {
            RedisUtils.deleteObject(key);
        }
    }
}
