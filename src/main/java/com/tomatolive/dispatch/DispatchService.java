package com.tomatolive.dispatch;

import com.tomatolive.common.ApiException;
import com.tomatolive.common.Geo;
import com.tomatolive.orders.*;
import com.tomatolive.riders.LocationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/**
 * Race safety: every change to an assignment happens in a transaction that locks the order row first and
 * the rider row second. A rider's load is counted from accepted orders plus pending offers while the rider
 * row is locked, so two workers cannot both take the last slot.
 */
@Service
public class DispatchService {
    public record Offer(String offerId, String orderId) {}
    private enum Result { OFFERED, RIDER_UNAVAILABLE, ORDER_DONE }

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final OrderRepository orders;
    private final LocationService locations;
    private final DispatchQueue queue;
    private final ApplicationEventPublisher events;
    private final int offerSeconds;
    private final double radiusKm;

    public DispatchService(JdbcTemplate db, TransactionTemplate tx, OrderRepository orders, LocationService locations,
                           DispatchQueue queue, ApplicationEventPublisher events,
                           @Value("${app.offer-timeout-seconds}") int offerSeconds,
                           @Value("${app.dispatch-radius-km}") double radiusKm) {
        this.db = db;
        this.tx = tx;
        this.orders = orders;
        this.locations = locations;
        this.queue = queue;
        this.events = events;
        this.offerSeconds = offerSeconds;
        this.radiusKm = radiusKm;
    }

    /** Offers a READY order to the nearest free rider; retries later if there is none. */
    public void dispatch(String orderId) {
        Order order = orders.get(orderId);
        if (order.status() != OrderStatus.READY || order.riderId() != null) return;
        Geo.Point restaurant = orders.restaurantLocation(order.restaurantId());
        List<String> candidates = locations.nearby(restaurant, radiusKm);

        // riders who already let this order's offer lapse go to the back: everyone else is tried first
        Map<String, Instant> tried = new HashMap<>();
        db.query("SELECT rider_id, max(created_at) FROM offers WHERE order_id = ? GROUP BY rider_id",
                rs -> { tried.put(rs.getString(1), rs.getTimestamp(2).toInstant()); }, orderId);
        List<String> ordered = new ArrayList<>(candidates.stream().filter(r -> !tried.containsKey(r)).toList());
        candidates.stream().filter(tried::containsKey).sorted(Comparator.comparing(tried::get)).forEach(ordered::add);

        for (String riderId : ordered) {
            Result result = tryOffer(orderId, riderId);
            if (result != Result.RIDER_UNAVAILABLE) return;
        }
        queue.enqueue(orderId, 2000);
    }

    private Result tryOffer(String orderId, String riderId) {
        return tx.execute(s -> {
            Order o = orders.lock(orderId);
            if (o.status() != OrderStatus.READY || o.riderId() != null || pendingFor(orderId)) return Result.ORDER_DONE;
            Integer capacity = lockRider(riderId);
            if (capacity == null || load(riderId) >= capacity) return Result.RIDER_UNAVAILABLE;
            db.update("INSERT INTO offers(id, order_id, rider_id, status, expires_at) VALUES (?,?,?,'PENDING',?)",
                    UUID.randomUUID().toString(), orderId, riderId, Timestamp.from(Instant.now().plusSeconds(offerSeconds)));
            return Result.OFFERED;
        });
    }

    public String accept(String riderId, String offerId) {
        List<String> found = db.queryForList("SELECT order_id FROM offers WHERE id = ? AND rider_id = ?",
                String.class, offerId, riderId);
        if (found.isEmpty()) throw ApiException.notFound("Offer");
        String orderId = found.get(0);
        boolean changed = Boolean.TRUE.equals(tx.execute(s -> {
            Order o = orders.lock(orderId);
            Integer capacity = lockRider(riderId);
            Map<String, Object> offer = db.queryForMap("SELECT status, expires_at FROM offers WHERE id = ?", offerId);
            String status = (String) offer.get("status");
            if (status.equals("ACCEPTED") && riderId.equals(o.riderId())) return false; // repeated accept
            boolean expired = ((Timestamp) offer.get("expires_at")).toInstant().isBefore(Instant.now());
            if (!status.equals("PENDING") || expired) {
                throw ApiException.conflict("OFFER_EXPIRED", "This offer is no longer available");
            }
            if (o.status() != OrderStatus.READY || o.riderId() != null) {
                throw ApiException.conflict("ORDER_UNAVAILABLE", "This order is no longer waiting for a rider");
            }
            if (capacity == null || activeOrders(riderId) >= capacity) {
                throw ApiException.conflict("RIDER_AT_CAPACITY", "You are already carrying the most orders you can");
            }
            db.update("UPDATE offers SET status = 'ACCEPTED' WHERE id = ?", offerId);
            db.update("UPDATE orders SET rider_id = ? WHERE id = ?", riderId, orderId);
            orders.addEvent(orderId, "RIDER_ASSIGNED");
            return true;
        }));
        if (changed) events.publishEvent(new OrderChanged(orderId));
        return orderId;
    }

    public List<Offer> pendingOffers(String riderId) {
        return db.query("SELECT id, order_id FROM offers WHERE rider_id = ? AND status = 'PENDING' AND expires_at > ? ORDER BY created_at",
                (rs, i) -> new Offer(rs.getString(1), rs.getString(2)), riderId, Timestamp.from(Instant.now()));
    }

    public void expireOffers() {
        List<String> orderIds = db.queryForList(
                "UPDATE offers SET status = 'EXPIRED' WHERE status = 'PENDING' AND expires_at <= ? RETURNING order_id",
                String.class, Timestamp.from(Instant.now()));
        orderIds.forEach(id -> {
            orders.addEvent(id, "OFFER_EXPIRED");
            queue.enqueue(id, 0);
        });
    }

    /** Recovers orders whose queue job was lost, for example if the process stopped mid-dispatch. */
    public void requeueStranded() {
        db.queryForList("SELECT id FROM orders o WHERE status = 'READY' AND rider_id IS NULL AND NOT EXISTS "
                        + "(SELECT 1 FROM offers f WHERE f.order_id = o.id AND f.status = 'PENDING')", String.class)
                .forEach(id -> queue.enqueue(id, 0));
    }

    private boolean pendingFor(String orderId) {
        Integer n = db.queryForObject("SELECT count(*) FROM offers WHERE order_id = ? AND status = 'PENDING'", Integer.class, orderId);
        return n != null && n > 0;
    }

    private Integer lockRider(String riderId) {
        List<Integer> c = db.queryForList("SELECT capacity FROM users WHERE id = ? AND role = 'rider' FOR UPDATE", Integer.class, riderId);
        return c.isEmpty() ? null : c.get(0);
    }

    private int activeOrders(String riderId) {
        Integer n = db.queryForObject("SELECT count(*) FROM orders WHERE rider_id = ? AND status IN ('READY','PICKED_UP')",
                Integer.class, riderId);
        return n == null ? 0 : n;
    }

    private int load(String riderId) {
        Integer pending = db.queryForObject("SELECT count(*) FROM offers WHERE rider_id = ? AND status = 'PENDING'",
                Integer.class, riderId);
        return activeOrders(riderId) + (pending == null ? 0 : pending);
    }
}
