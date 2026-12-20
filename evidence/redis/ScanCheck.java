import com.a02.boot.framework.core.utils.SpringUtils;
import com.a02.boot.framework.redis.config.RedisAutoConfiguration;
import com.a02.boot.framework.redis.config.properties.RedissonProperties;
import com.a02.boot.framework.redis.utils.RedisUtils;
import org.redisson.Redisson;
import org.redisson.config.Config;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/** Run each mode in a fresh JVM. Only use the temporary Redis created by run.py. */
public final class ScanCheck {
    private static final int ROWS = 24576, WIDTH = 4096;
    private static final String FILL = "x".repeat(WIDTH);

    // A swapped field/value pair must fail even if both values have the right length.
    private static String value(int i) {
        String prefix = Integer.toString(i) + ":";
        return prefix + FILL.substring(prefix.length());
    }

    public static void main(String[] args) {
        String mode = args[0];
        String key = System.getenv("TEST_REDIS_KEY");
        if (key == null || !key.matches("a02-proof:[a-f0-9]{32}")) throw new IllegalArgumentException("key");
        int port = Integer.parseInt(System.getenv("TEST_REDIS_PORT"));
        Config config = new Config();
        config.useSingleServer().setAddress("redis://127.0.0.1:" + port).setTimeout(30000);
        new RedisAutoConfiguration().redissonCustomizer(new RedissonProperties()).customize(config);
        var client = Redisson.create(config);
        try {
            var factory = new DefaultListableBeanFactory();
            factory.registerSingleton("redisson", client);
            new SpringUtils().postProcessBeanFactory(factory);
            if (mode.equals("write")) {
                if (RedisUtils.isExistsObject(key)) throw new AssertionError("test key already present");
                for (int start = 0; start < ROWS; start += 128) {
                    Map<String, String> batch = new HashMap<>();
                    for (int i = start; i < start + 128; i++) batch.put("item:" + i, value(i));
                    RedisUtils.setCacheMap(key, batch);
                }
                RedisUtils.expire(key, 900L);
                if (client.getMap(key).size() != ROWS) throw new AssertionError("wrong input size");
                System.out.printf("DATA rows=%d width=%d bytes=%d%n", ROWS, WIDTH, ROWS * WIDTH);
                return;
            }
            BitSet seen = new BitSet(ROWS);
            long[] visits = {0};
            BiConsumer<String, String> check = (field, actual) -> {
                int i = Integer.parseInt(field.substring(5));
                if (i < 0 || i >= ROWS || !field.equals("item:" + i) || !value(i).equals(actual)) {
                    throw new AssertionError("wrong field or value");
                }
                seen.set(i);
                visits[0]++;
            };
            long before = RedisUtils.getTimeToLive(key);
            switch (mode) {
                case "scan" -> RedisUtils.<String>forEachCacheMapEntry(key, 64, check);
                case "read" -> RedisUtils.<String>getCacheMap(key).forEach(check);
                default -> throw new IllegalArgumentException(mode);
            }
            long after = RedisUtils.getTimeToLive(key);
            if (seen.cardinality() != ROWS || after <= 0 || after > before) {
                throw new AssertionError("incomplete read or changed expiration");
            }
            System.out.printf("PASS mode=%s heap=%d visits=%d unique=%d bytes=%d ttl=%d before=%d%n",
                    mode, Runtime.getRuntime().maxMemory(), visits[0], seen.cardinality(), ROWS * WIDTH, after, before);
        } finally {
            client.shutdown();
        }
    }
}
