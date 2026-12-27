package com.tomatolive;

import com.tomatolive.auth.UserService;
import com.tomatolive.common.ApiException;
import com.tomatolive.common.Geo;
import com.tomatolive.dispatch.DispatchService;
import com.tomatolive.riders.LocationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Needs a throwaway Postgres and Redis: it empties both. */
@SpringBootTest(properties = "app.worker-enabled=false")
class DispatchRaceTest {
    private static final Geo.Point CITY = new Geo.Point(12.9716, 77.5946);

    @Autowired DispatchService dispatch;
    @Autowired UserService users;
    @Autowired LocationService locations;
    @Autowired JdbcTemplate db;
    @Autowired StringRedisTemplate redis;

    @BeforeEach
    void clean() {
        db.execute("TRUNCATE users, orders, order_events, idempotency_keys, offers, payment_events CASCADE");
        redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) c -> { c.serverCommands().flushDb(); return null; });
    }

    @Test
    void parallelDispatchNeverExceedsCapacityOrDoubleAssigns() throws Exception {
        List<String> riders = riders(5);
        List<String> orders = readyOrders(30);

        // every order is dispatched by four workers at once
        List<String> jobs = new ArrayList<>();
        for (int i = 0; i < 4; i++) jobs.addAll(orders);
        inParallel(jobs, dispatch::dispatch);

        assertEquals(0, count("SELECT count(*) FROM (SELECT order_id FROM offers WHERE status='PENDING' GROUP BY 1 HAVING count(*)>1) x"));
        assertEquals(0, count("SELECT count(*) FROM (SELECT rider_id FROM offers WHERE status='PENDING' GROUP BY 1 HAVING count(*)>2) x"));
        assertEquals(10, count("SELECT count(*) FROM offers WHERE status='PENDING'"));

        // every offer is accepted several times at once
        List<String[]> accepts = new ArrayList<>();
        for (String r : riders) {
            dispatch.pendingOffers(r).forEach(o -> {
                for (int i = 0; i < 4; i++) accepts.add(new String[]{r, o.offerId()});
            });
        }
        inParallel(accepts, a -> {
            try {
                dispatch.accept(a[0], a[1]);
            } catch (ApiException ignored) {
                // losing a race is expected
            }
        });

        assertEquals(10, count("SELECT count(*) FROM orders WHERE rider_id IS NOT NULL"));
        assertEquals(0, count("SELECT count(*) FROM (SELECT rider_id FROM orders WHERE rider_id IS NOT NULL GROUP BY 1 HAVING count(*)>2) x"));
        assertEquals(10, count("SELECT count(*) FROM offers WHERE status='ACCEPTED'"));
    }

    @Test
    void expiredOfferMovesToTheNextRider() {
        riders(2);
        String order = readyOrders(1).get(0);
        dispatch.dispatch(order);
        String first = db.queryForObject("SELECT rider_id FROM offers", String.class);

        db.update("UPDATE offers SET expires_at = now() - interval '1 second'");
        dispatch.expireOffers();
        dispatch.dispatch(order);

        String second = db.queryForObject("SELECT rider_id FROM offers WHERE status='PENDING'", String.class);
        org.junit.jupiter.api.Assertions.assertNotEquals(first, second);
    }

    private List<String> riders(int n) {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String id = users.create("rider", null, null, "r", null, 2);
            locations.ping(id, CITY);
            ids.add(id);
        }
        return ids;
    }

    private List<String> readyOrders(int n) {
        String restaurant = users.create("restaurant", null, null, "x", CITY, 2);
        String customer = users.create("customer", null, null, "c", CITY, 2);
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String id = UUID.randomUUID().toString();
            db.update("INSERT INTO orders(id, customer_id, restaurant_id, status, payment_status, total, items, drop_lat, drop_lng) "
                    + "VALUES (?,?,?,'READY','PAID',100,'[]',?,?)", id, customer, restaurant, CITY.lat(), CITY.lng());
            ids.add(id);
        }
        return ids;
    }

    private int count(String sql) { return db.queryForObject(sql, Integer.class); }

    private <T> void inParallel(List<T> items, java.util.function.Consumer<T> work) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (T item : items) {
            futures.add(pool.submit(() -> {
                start.await();
                work.accept(item);
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) f.get(60, TimeUnit.SECONDS);
        pool.shutdown();
    }
}
