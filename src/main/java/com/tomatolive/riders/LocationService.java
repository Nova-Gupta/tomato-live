package com.tomatolive.riders;

import com.tomatolive.common.Geo;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

/** Current rider positions live only in Redis: one GEO set and one "last seen" sorted set. */
@Service
public class LocationService {
    private static final String GEO = "riders:geo";
    private static final String SEEN = "riders:seen";

    private final StringRedisTemplate redis;
    private final long offlineMs;

    public LocationService(StringRedisTemplate redis, @Value("${app.rider-offline-seconds}") long offlineSeconds) {
        this.redis = redis;
        this.offlineMs = offlineSeconds * 1000;
    }

    public void ping(String riderId, Geo.Point at) {
        redis.opsForGeo().add(GEO, new Point(at.lng(), at.lat()), riderId);
        redis.opsForZSet().add(SEEN, riderId, System.currentTimeMillis());
    }

    public boolean online(String riderId) {
        Double seen = redis.opsForZSet().score(SEEN, riderId);
        return seen != null && System.currentTimeMillis() - seen < offlineMs;
    }

    /** Null if the rider is offline. */
    public Geo.Point position(String riderId) {
        if (riderId == null || !online(riderId)) return null;
        List<Point> p = redis.opsForGeo().position(GEO, riderId);
        return p == null || p.isEmpty() || p.get(0) == null ? null : new Geo.Point(p.get(0).getY(), p.get(0).getX());
    }

    /** Online riders within the radius, nearest first. */
    public List<String> nearby(Geo.Point center, double radiusKm) {
        var results = redis.opsForGeo().search(GEO, GeoReference.fromCoordinate(center.lng(), center.lat()),
                new Distance(radiusKm, Metrics.KILOMETERS),
                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().sortAscending().limit(200));
        if (results == null) return List.of();
        return results.getContent().stream().map(r -> r.getContent().getName()).filter(this::online).toList();
    }

    @Scheduled(fixedDelay = 5000)
    void removeSilentRiders() {
        Set<String> silent = redis.opsForZSet().rangeByScore(SEEN, 0, System.currentTimeMillis() - offlineMs);
        if (silent == null || silent.isEmpty()) return;
        Object[] ids = silent.toArray();
        redis.opsForZSet().remove(GEO, ids);
        redis.opsForZSet().remove(SEEN, ids);
    }
}
