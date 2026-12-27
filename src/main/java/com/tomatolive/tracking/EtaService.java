package com.tomatolive.tracking;

import com.tomatolive.common.Geo;
import com.tomatolive.orders.Order;
import com.tomatolive.orders.OrderRepository;
import com.tomatolive.orders.OrderStatus;
import com.tomatolive.riders.LocationService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

/** Straight-line estimate: fixed city speed, fixed preparation time. */
@Service
public class EtaService {
    public static final int PREP_SECONDS = 15 * 60;
    private static final int ASSIGN_SECONDS = 5 * 60;
    private static final double KM_PER_SECOND = 20.0 / 3600;

    private final OrderRepository orders;
    private final LocationService locations;

    public EtaService(OrderRepository orders, LocationService locations) {
        this.orders = orders;
        this.locations = locations;
    }

    /** Seconds until delivery, or null when it cannot be estimated. */
    public Integer seconds(Order o) {
        if (o.status() == OrderStatus.DELIVERED) return 0;
        if (o.status() == OrderStatus.CANCELLED) return null;
        Geo.Point restaurant = orders.restaurantLocation(o.restaurantId());
        Geo.Point rider = locations.position(o.riderId());
        if (o.status() == OrderStatus.PICKED_UP) {
            return travel(rider != null ? rider : restaurant, o.drop());
        }
        int prep = 0;
        if (o.status() != OrderStatus.READY) {
            Instant accepted = orders.eventTimes(o.id()).get("ACCEPTED");
            long elapsed = accepted == null ? 0 : Duration.between(accepted, Instant.now()).toSeconds();
            prep = (int) Math.max(60, PREP_SECONDS - elapsed);
        }
        int toRestaurant = rider != null ? travel(rider, restaurant) : ASSIGN_SECONDS;
        return Math.max(prep, toRestaurant) + travel(restaurant, o.drop());
    }

    private int travel(Geo.Point from, Geo.Point to) {
        return (int) Math.ceil(Geo.km(from, to) / KM_PER_SECOND);
    }
}
