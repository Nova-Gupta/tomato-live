package com.tomatolive.dispatch;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/** Delayed queue on a Redis sorted set: member = order id, score = when it is due. */
@Component
public class DispatchQueue {
    private static final String KEY = "dispatch:queue";

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> POP = new DefaultRedisScript<>(
            "local ids = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1], 'LIMIT', 0, 50) "
                    + "if #ids > 0 then redis.call('ZREM', KEYS[1], unpack(ids)) end return ids", List.class);

    private final StringRedisTemplate redis;

    public DispatchQueue(StringRedisTemplate redis) { this.redis = redis; }

    public void enqueue(String orderId, long delayMs) {
        redis.opsForZSet().add(KEY, orderId, System.currentTimeMillis() + delayMs);
    }

    /** Atomically takes the jobs that are due, so two workers never get the same one. */
    @SuppressWarnings("unchecked")
    public List<String> popDue() {
        return (List<String>) redis.execute(POP, List.of(KEY), String.valueOf(System.currentTimeMillis()));
    }
}
