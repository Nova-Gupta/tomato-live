package com.tomatolive.support;

import com.tomatolive.orders.Order;
import com.tomatolive.orders.OrderRepository;
import com.tomatolive.riders.LocationService;
import com.tomatolive.tracking.EtaService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Rule-based, so the same data always gives the same reason. */
@Service
public class DelayClassifier {
    public record Delay(boolean late, String reason, String explanation, long minutesSinceOrder) {}

    private static final int PROMISE_MINUTES = 45;

    private final OrderRepository orders;
    private final LocationService locations;

    public DelayClassifier(OrderRepository orders, LocationService locations) {
        this.orders = orders;
        this.locations = locations;
    }

    public Delay classify(Order o) {
        List<OrderRepository.Event> events = orders.events(o.id());
        Map<String, Instant> at = orders.eventTimes(o.id());
        Instant end = at.getOrDefault("DELIVERED", at.getOrDefault("CANCELLED", Instant.now()));
        long age = Duration.between(o.createdAt(), end).toMinutes();
        boolean late = age > PROMISE_MINUTES;
        return switch (o.status()) {
            case CANCELLED -> new Delay(false, "CANCELLED", "The order was cancelled.", age);
            case DELIVERED -> new Delay(late, late ? "DELIVERED_LATE" : "NONE", "The order has been delivered.", age);
            case PLACED -> o.paymentStatus().equals("PAID")
                    ? new Delay(late || since(o.createdAt()) > 5, "RESTAURANT_NOT_ACCEPTED",
                        "Payment succeeded and the restaurant has not accepted the order yet.", age)
                    : new Delay(late || since(o.createdAt()) > 5, "PAYMENT_PENDING",
                        "Payment has not been confirmed yet.", age);
            case ACCEPTED -> new Delay(late || since(at.get("ACCEPTED")) > EtaService.PREP_SECONDS / 60, "FOOD_PREPARATION",
                    "The restaurant is still preparing the food.", age);
            case READY -> {
                if (o.riderId() != null) {
                    yield new Delay(late || since(at.get("RIDER_ASSIGNED")) > 10, "RIDER_PICKUP_PENDING",
                            "A rider is assigned but has not picked up the food yet.", age);
                }
                boolean declined = events.stream().anyMatch(e -> e.event().equals("OFFER_EXPIRED"));
                yield new Delay(late || since(at.get("READY")) > 3,
                        declined ? "RIDERS_NOT_ACCEPTING" : "WAITING_FOR_RIDER",
                        declined ? "The food is ready, but riders offered this order have not accepted it."
                                : "The food is ready and we are looking for a rider.", age);
            }
            case PICKED_UP -> {
                boolean silent = !locations.online(o.riderId());
                yield new Delay(late, silent ? "RIDER_SIGNAL_LOST" : "IN_TRANSIT",
                        silent ? "The rider has the food but their location has not updated recently."
                                : "The rider has the food and is on the way.", age);
            }
        };
    }

    private long since(Instant t) { return t == null ? 0 : Duration.between(t, Instant.now()).toMinutes(); }
}
