package com.tomatolive.tracking;

import com.tomatolive.common.Geo;
import com.tomatolive.orders.*;
import com.tomatolive.riders.LocationService;
import com.tomatolive.riders.RiderLocationUpdated;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SSE fan-out held in memory, which suits one deployed instance.
 * A very slow client can delay the sending thread; a larger system would give each client its own queue.
 */
@Service
public class TrackingService {
    private final Map<String, List<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final OrderRepository orders;
    private final LocationService locations;
    private final EtaService eta;

    public TrackingService(OrderRepository orders, LocationService locations, EtaService eta) {
        this.orders = orders;
        this.locations = locations;
        this.eta = eta;
    }

    public SseEmitter subscribe(String orderId) {
        SseEmitter emitter = new SseEmitter(0L);
        subscribers.compute(orderId, (k, list) -> {
            List<SseEmitter> l = list == null ? new CopyOnWriteArrayList<>() : list;
            l.add(emitter);
            return l;
        });
        Runnable remove = () -> remove(orderId, emitter);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(e -> remove.run());
        Order o = orders.get(orderId);
        send(orderId, emitter, "status", snapshot(o));
        if (finished(o)) emitter.complete();
        return emitter;
    }

    @EventListener
    void onOrderChanged(OrderChanged event) {
        List<SseEmitter> list = subscribers.get(event.orderId());
        if (list == null) return;
        Order o = orders.get(event.orderId());
        Map<String, Object> data = snapshot(o);
        list.forEach(e -> {
            send(o.id(), e, "status", data);
            if (finished(o)) e.complete();
        });
    }

    @EventListener
    void onRiderMoved(RiderLocationUpdated event) {
        if (subscribers.isEmpty()) return;
        for (Order o : orders.activeForRider(event.riderId())) broadcast(o, "location");
    }

    /** Keeps connections alive and refreshes the ETA while nothing else happens. */
    @Scheduled(fixedDelay = 10000)
    void heartbeat() {
        subscribers.keySet().forEach(id -> broadcast(orders.get(id), "eta"));
    }

    private void broadcast(Order o, String name) {
        List<SseEmitter> list = subscribers.get(o.id());
        if (list == null) return;
        Map<String, Object> data = snapshot(o);
        list.forEach(e -> send(o.id(), e, name, data));
    }

    public Map<String, Object> snapshot(Order o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("order_id", o.id());
        m.put("status", o.status());
        m.put("payment_status", o.paymentStatus());
        m.put("rider_id", o.riderId());
        Geo.Point rider = finished(o) ? null : locations.position(o.riderId());
        m.put("rider_location", rider);
        m.put("eta_seconds", eta.seconds(o));
        return m;
    }

    private boolean finished(Order o) {
        return o.status() == OrderStatus.DELIVERED || o.status() == OrderStatus.CANCELLED;
    }

    private void send(String orderId, SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            remove(orderId, emitter);
        }
    }

    private void remove(String orderId, SseEmitter emitter) {
        subscribers.computeIfPresent(orderId, (k, list) -> {
            list.remove(emitter);
            return list.isEmpty() ? null : list;
        });
    }
}
