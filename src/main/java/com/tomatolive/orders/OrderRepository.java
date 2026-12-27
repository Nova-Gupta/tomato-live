package com.tomatolive.orders;

import com.tomatolive.common.ApiException;
import com.tomatolive.common.Geo;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
public class OrderRepository {
    public record Event(String event, Instant at) {}

    private static final RowMapper<Order> ROW = (rs, i) -> new Order(
            rs.getString("id"), rs.getString("customer_id"), rs.getString("restaurant_id"), rs.getString("rider_id"),
            OrderStatus.valueOf(rs.getString("status")), rs.getString("payment_status"), rs.getBigDecimal("total"),
            rs.getString("items"), rs.getDouble("drop_lat"), rs.getDouble("drop_lng"), rs.getString("cancel_reason"),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcTemplate db;

    public OrderRepository(JdbcTemplate db) { this.db = db; }

    public Order get(String id) { return one("SELECT * FROM orders WHERE id = ?", id); }

    /** Row lock; call only inside a transaction. Lock the order before any rider. */
    public Order lock(String id) { return one("SELECT * FROM orders WHERE id = ? FOR UPDATE", id); }

    private Order one(String sql, String id) {
        List<Order> found = db.query(sql, ROW, id);
        if (found.isEmpty()) throw ApiException.notFound("Order");
        return found.get(0);
    }

    public List<Order> recentForCustomer(String customerId) {
        return db.query("SELECT * FROM orders WHERE customer_id = ? ORDER BY created_at DESC LIMIT 10", ROW, customerId);
    }

    public List<Order> activeForRider(String riderId) {
        return db.query("SELECT * FROM orders WHERE rider_id = ? AND status IN ('READY','PICKED_UP') ORDER BY created_at", ROW, riderId);
    }

    public List<Order> open(int limit) {
        return db.query("SELECT * FROM orders WHERE status NOT IN ('DELIVERED','CANCELLED') ORDER BY created_at LIMIT ?", ROW, limit);
    }

    public Geo.Point restaurantLocation(String restaurantId) {
        List<Geo.Point> p = db.query("SELECT lat, lng FROM users WHERE id = ? AND role = 'restaurant' AND lat IS NOT NULL",
                (rs, i) -> new Geo.Point(rs.getDouble(1), rs.getDouble(2)), restaurantId);
        return p.isEmpty() ? null : p.get(0);
    }

    public void addEvent(String orderId, String event) {
        db.update("INSERT INTO order_events(order_id, event, at) VALUES (?,?,?)", orderId, event, Timestamp.from(Instant.now()));
    }

    public List<Event> events(String orderId) {
        return db.query("SELECT event, at FROM order_events WHERE order_id = ? ORDER BY id",
                (rs, i) -> new Event(rs.getString(1), rs.getTimestamp(2).toInstant()), orderId);
    }

    /** When each event last happened. */
    public Map<String, Instant> eventTimes(String orderId) {
        Map<String, Instant> times = new LinkedHashMap<>();
        events(orderId).forEach(e -> times.put(e.event(), e.at()));
        return times;
    }
}
