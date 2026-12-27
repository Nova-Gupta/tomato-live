package com.tomatolive.orders;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.tomatolive.common.Geo;

import java.math.BigDecimal;
import java.time.Instant;

public record Order(String id, String customerId, String restaurantId, String riderId, OrderStatus status,
                    String paymentStatus, BigDecimal total, @JsonRawValue String items,
                    double dropLat, double dropLng, String cancelReason, Instant createdAt) {
    public Geo.Point drop() { return new Geo.Point(dropLat, dropLng); }
}
