package com.tomatolive.orders;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.auth.Principal;
import com.tomatolive.common.ApiException;
import com.tomatolive.common.Geo;
import com.tomatolive.dispatch.DispatchQueue;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Service
public class OrderService {
    public record Item(String name, int quantity, BigDecimal price) {}
    public record Created(Order order, boolean replayed) {}

    private final OrderRepository orders;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final DispatchQueue queue;
    private final ApplicationEventPublisher events;

    public OrderService(OrderRepository orders, JdbcTemplate db, TransactionTemplate tx, ObjectMapper json,
                        DispatchQueue queue, ApplicationEventPublisher events) {
        this.orders = orders;
        this.db = db;
        this.tx = tx;
        this.json = json;
        this.queue = queue;
        this.events = events;
    }

    public Created create(String customerId, String idemKey, String restaurantId, List<Item> items, Geo.Point drop) {
        Geo.Point restaurant = orders.restaurantLocation(restaurantId);
        if (restaurant == null) throw ApiException.badRequest("restaurant_id does not match a restaurant");
        BigDecimal total = items.stream()
                .map(i -> i.price().multiply(BigDecimal.valueOf(i.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
        if (total.compareTo(new BigDecimal("1000000")) > 0) throw ApiException.badRequest("order total is too large");
        String itemsJson = write(items);
        String hash = sha256(restaurantId + itemsJson + (drop == null ? "" : drop.toString()));
        Geo.Point to = drop != null ? drop : customerLocation(customerId, restaurant);
        String id = UUID.randomUUID().toString();

        boolean replayed = Boolean.TRUE.equals(tx.execute(s -> {
            // a concurrent request with the same key blocks here until the first one commits
            int inserted = db.update("INSERT INTO idempotency_keys(customer_id, idem_key, request_hash, order_id) "
                    + "VALUES (?,?,?,?) ON CONFLICT DO NOTHING", customerId, idemKey, hash, id);
            if (inserted == 0) return true;
            db.update("INSERT INTO orders(id, customer_id, restaurant_id, status, total, items, drop_lat, drop_lng) "
                            + "VALUES (?,?,?,'PLACED',?,?,?,?)",
                    id, customerId, restaurantId, total, itemsJson, to.lat(), to.lng());
            orders.addEvent(id, "PLACED");
            return false;
        }));
        if (!replayed) return new Created(orders.get(id), false);

        Map<String, Object> first = db.queryForMap(
                "SELECT request_hash, order_id FROM idempotency_keys WHERE customer_id = ? AND idem_key = ?", customerId, idemKey);
        if (!hash.equals(first.get("request_hash"))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_KEY_REUSED",
                    "This Idempotency-Key was already used with a different request");
        }
        return new Created(orders.get((String) first.get("order_id")), true);
    }

    public Order changeStatus(String orderId, OrderStatus next, Principal who, String reason) {
        boolean changed = Boolean.TRUE.equals(tx.execute(s -> {
            Order o = orders.lock(orderId);
            checkOwnership(o, who);
            if (o.status() == next) return false; // repeating a request is harmless
            if (!o.status().canMoveTo(next)) {
                throw ApiException.conflict("ILLEGAL_TRANSITION", "Cannot move from " + o.status() + " to " + next);
            }
            if (!o.status().allowedFor(who.role(), next)) throw ApiException.forbidden();
            if (next == OrderStatus.ACCEPTED && !o.paymentStatus().equals("PAID")) {
                throw ApiException.conflict("PAYMENT_REQUIRED", "The order cannot be accepted before payment succeeds");
            }
            if (next == OrderStatus.PICKED_UP && o.riderId() == null) {
                throw ApiException.conflict("NO_RIDER", "No rider has accepted this order yet");
            }
            db.update("UPDATE orders SET status = ?, cancel_reason = ? WHERE id = ?",
                    next.name(), next == OrderStatus.CANCELLED ? reason : o.cancelReason(), orderId);
            if (next == OrderStatus.CANCELLED) {
                db.update("UPDATE offers SET status = 'CANCELLED' WHERE order_id = ? AND status = 'PENDING'", orderId);
                if (o.paymentStatus().equals("PAID")) {
                    db.update("UPDATE orders SET payment_status = 'REFUND_DUE' WHERE id = ?", orderId);
                }
            }
            orders.addEvent(orderId, next.name());
            return true;
        }));
        if (changed) {
            if (next == OrderStatus.READY) queue.enqueue(orderId, 0);
            events.publishEvent(new OrderChanged(orderId));
        }
        return orders.get(orderId);
    }

    /** Read access: the customer, the restaurant, the assigned or offered rider, or an admin. */
    public Order view(String orderId, Principal who) {
        Order o = orders.get(orderId);
        if (who.is("rider") && !who.id().equals(o.riderId())) {
            Integer offered = db.queryForObject("SELECT count(*) FROM offers WHERE order_id = ? AND rider_id = ? AND status = 'PENDING'",
                    Integer.class, orderId, who.id());
            if (offered != null && offered > 0) return o;
        }
        checkOwnership(o, who);
        return o;
    }

    private void checkOwnership(Order o, Principal who) {
        boolean mine = switch (who.role()) {
            case "admin" -> true;
            case "customer" -> who.id().equals(o.customerId());
            case "restaurant" -> who.id().equals(o.restaurantId());
            case "rider" -> who.id().equals(o.riderId());
            default -> false;
        };
        if (!mine) throw ApiException.forbidden();
    }

    private Geo.Point customerLocation(String customerId, Geo.Point fallback) {
        List<Geo.Point> p = db.query("SELECT lat, lng FROM users WHERE id = ? AND lat IS NOT NULL",
                (rs, i) -> new Geo.Point(rs.getDouble(1), rs.getDouble(2)), customerId);
        return p.isEmpty() ? fallback : p.get(0);
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
